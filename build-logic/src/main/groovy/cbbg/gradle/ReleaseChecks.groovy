package cbbg.gradle

import groovy.json.JsonOutput
import java.nio.file.Files
import java.security.MessageDigest
import org.gradle.api.GradleException
import org.gradle.api.logging.Logging

class ReleaseChecks {
    private static final String DIRECTORY_OPTION = '--dir'
    private static final String REPOSITORY_OPTION = '--repo'
    private static final String RELEASE = 'release'
    private static final String DOWNLOAD = 'download'
    private static final String PATTERN_OPTION = '--pattern'
    private static final String TAG_REF_PREFIX = 'refs/tags/'
    private static final String COMMITS_PATH = '/commits/'
    private static final String RELEASE_TAGS_PATH = '/releases/tags/'
    private static final String SHA256_PREFIX = 'sha256:'
    private static final String ARTIFACT = 'artifact'
    private static final String SOURCES = 'sources'
    private static final String PROVENANCE_FILE = 'provenance.jsonl'
    private static final String REPOSITORIES_PATH = 'repos/'
    private static final String UTF8 = 'UTF-8'
    private static final String UTILITIES = 'utilities'
    private static final String UTILITIES_SOURCES = 'utilities_sources'
    private static final String LIBRARY = 'library'
    private static final String LIBRARY_SOURCES = 'library_sources'
    private static final String CANDIDATE_FILE = 'candidate.json'
    private static final String CHECKSUMS_FILE = 'SHA256SUMS'
    private static final String VERIFY_OPTION = '--verify'
    private static final String PEEL_TO_COMMIT = '^{commit}'
    private static final String TAG_MISMATCH_MESSAGE = 'Live release tag differs from source checkout'
    private static final String REV_PARSE = 'rev-parse'

    private static final String PREDICATE = 'https://slsa.dev/provenance/v1'

    // gh may leave partial files on failure. Only promote a complete attempt for verification.
    static void downloadAssets(List<String> command, File source, File destination, Closure run,
                               Closure pause = { Thread.sleep(it) }) {
        for (int attempt = 1; ; attempt++) {
            File staging = Files.createTempDirectory(destination.toPath(), '.download-').toFile()
            try {
                run(command + [DIRECTORY_OPTION, staging.absolutePath], source)
                staging.eachFile { file ->
                    Files.move(file.toPath(), destination.toPath().resolve(file.name))
                }
                return
            } catch (GradleException failure) {
                if (attempt >= 3 || !(failure.message =~ /\bHTTP (500|502|503|504)\b/)) {
                    throw failure
                }
            } finally {
                removeTree(staging)
            }
            long delay = 1000L << (attempt - 1)
            Logging.getLogger(ReleaseChecks).warn('GitHub download failed with a server error. Retrying in {} ms (attempt {}/3).',
                    delay, attempt + 1)
            pause(delay)
        }
    }

    private static Object verifySubject(File file, File bundle, String repo, String commit, String tag,
                                        File directory, Closure run) {
        List<String> command = ['gh', 'attestation', 'verify', file.absolutePath,
                '--bundle', bundle.absolutePath, REPOSITORY_OPTION, repo,
                '--signer-workflow', repo + '/.github/workflows/release.yml',
                '--signer-digest', commit, '--source-digest', commit,
                '--source-ref', TAG_REF_PREFIX + tag, '--deny-self-hosted-runners',
                '--predicate-type', PREDICATE, '--format', 'json']
        CandidateFiles.parse(new StringReader(run(command, directory) as String))
    }

    // A single signed statement can name every file. Only use gh's verified output for this bundle.
    private static boolean covers(Object verified, String hash) {
        verified instanceof List && !verified.isEmpty() && verified.every { item ->
            if (!(item instanceof Map) || !(item.verificationResult instanceof Map)) {
                return false
            }
            def statement = item.verificationResult.statement
            statement instanceof Map && statement.predicateType == PREDICATE &&
                    statement.subject instanceof List && statement.subject.any {
                        it instanceof Map && it.digest instanceof Map && it.digest.sha256 == hash
                    }
        }
    }

    static Map provenance(File manifest, File bundle, String repo, Closure run) {
        repository(repo)
        CandidateManifest candidate = new CandidateManifest(manifest)
        if (!bundle.isFile()) {
            throw new IllegalArgumentException('Missing attestation bundle: ' + bundle + '. Download provenance.jsonl from the same candidate as candidate.json and pass it with -Pbundle=<file>.')
        }
        String manifestHash = CandidateFiles.sha256(candidate.file)
        String bundleHash = CandidateFiles.sha256(bundle)
        Map<String, File> subjects = [(manifestHash): candidate.file]
        Map<File, String> files = [(candidate.file): manifestHash]
        candidate.records.values().each { record ->
            ([ARTIFACT, SOURCES] + (candidate.data.schema == 3 ? ['mapping'] : []) +
                    (record.containsKey(UTILITIES) ? [UTILITIES, UTILITIES_SOURCES] : []) +
                    (record.containsKey(LIBRARY) ? [LIBRARY, LIBRARY_SOURCES] : []) +
                    (record.containsKey('sbom') ? ['sbom'] : [])).each { kind ->
                File path = CandidateFiles.checked(candidate.file.parentFile, record[kind] as Map)
                String hash = record[kind].sha256
                files[path] = hash
                if (!subjects.containsKey(hash)) {
                    subjects[hash] = path
                }
            }
        }
        List reports = []
        Object verified = null
        subjects.each { String hash, File path ->
            stable(path, hash, bundle, bundleHash)
            if (!covers(verified, hash)) {
                verified = verifySubject(path, bundle, repo, candidate.data.commit, candidate.data.release,
                        candidate.file.parentFile, run)
                if (!covers(verified, hash)) {
                    throw new IllegalArgumentException('Verified attestation does not identify candidate file: ' + path.name)
                }
            }
            stable(path, hash, bundle, bundleHash)
            reports << [sha256: hash, attestations: verified]
        }
        if (files.any { path, hash -> CandidateFiles.sha256(path) != hash }) {
            throw new IllegalArgumentException('Candidate files changed during verification')
        }
        [manifest_sha256: manifestHash, bundle_sha256: bundleHash, repository: repo,
         source_commit: candidate.data.commit, release: candidate.data.release,
         subjects: reports, releaseAcceptance: false]
    }

    static Map verify(File manifest, Map results, File bundle, File sourceRoot, String repo, Closure run, Map reuse = [:]) {
        CandidateManifest candidate = new CandidateManifest(manifest)
        List<String> selected = candidate.data.selected_targets as List<String>
        if (!(results instanceof Map) || results.keySet() != selected.toSet()) {
            throw new IllegalArgumentException('Result indexes must cover exactly the selected targets. Required: ' +
                    selected.join(', ') + '; supplied: ' + results?.keySet()?.join(', ') +
                    '. Pass -Presults.<target-id>=<index.json> for each Fabric runtime, including aliases, ' +
                    'and -Presults.<target-id>=<directory> for Forge and NeoForge.')
        }
        List<File> indexes = selected.collect { id -> new File(results[id].toString()).canonicalFile }
        if (indexes.toSet().size() != indexes.size()) {
            throw new IllegalArgumentException('Each runtime target needs its own result path. Run packaged acceptance separately for each selected loader and Minecraft version.')
        }
        String hash = CandidateFiles.sha256(candidate.file)
        Map expected = [manifest_sha256: hash, source_commit: candidate.data.commit,
                        release: candidate.data.release]
        Map review = [:]
        Map prior = [:]
        if (reuse) {
            review = CandidateFiles.read(reuse.file) as Map
            if (CandidateFiles.sha256(reuse.file) != reuse.sha256 || review.candidate != hash ||
                    review.previous != CandidateFiles.sha256(reuse.previous) || !review.targets ||
                    !selected.containsAll(review.targets.keySet())) {
                throw new IllegalArgumentException('Acceptance review does not match the selected drafts')
            }
            prior = provenance(reuse.previous, new File(reuse.previous.parentFile, PROVENANCE_FILE), repo, run)
            identity(prior, [release: expected.release, manifest_sha256: review.previous])
        }
        Map packages = candidate.verifyPackages(sourceRoot)
        Map targets = [:]
        selected.each { id ->
            Map packageReport = packages[id] as Map
            identity(packageReport, expected, id)
            File resultsPath = indexes[selected.indexOf(id)]
            Map specification = candidate.specifications[id]
            String loader = specification.loader
            List<String> command = runtimeCommand(specification, candidate.identity.product, candidate.file, id, resultsPath, sourceRoot)
            boolean archived = review && review.targets.containsKey(id)
            if (archived) {
                command = ['python3', reuse.verifier.absolutePath, '--candidate', candidate.file.absolutePath,
                           '--previous', reuse.previous.absolutePath, '--target', id, '--results', resultsPath.absolutePath,
                           '--review', reuse.file.absolutePath]
            }
            String result = run(command, sourceRoot) as String
            Object parsed = CandidateFiles.parse(new StringReader(result))
            if (!(parsed instanceof Map)) {
                throw new IllegalArgumentException('Invalid runtime validation result')
            }
            Map runtime = (Map) parsed
            if (archived) {
                identity(runtime, [manifest_sha256: prior.manifest_sha256, source_commit: prior.source_commit,
                                   release: expected.release, candidate_sha256: candidate.records[id].artifact.sha256,
                                   reviewed_inputs: review.targets[id]], id)
            } else {
                identity(runtime, expected, id)
            }
            if (CandidateManifest.usesClassicForgeLocks(specification) && runtime.candidateMatrixComplete != true) {
                throw new IllegalArgumentException('Forge candidate runtime matrix is incomplete')
            }
            if (usesModernForgeRunner(specification, candidate.identity.product)) {
                verifyInstalledRuntime(runtime, candidate.records[id] as Map, sourceRoot, 'cbbg',
                        'scripts/forge_modern_smoke.py', loader == 'forge' ? 'Forge' : 'NeoForge',
                        archived ? review.targets[id].runner : null)
            } else if (loader == 'neoforge') {
                verifyNeoForgeRuntime(runtime, candidate.records[id] as Map, sourceRoot, candidate.identity.product,
                        archived ? review.targets[id].runner : null)
            }
            targets[id] = [package: packageReport, runtime: runtime]
        }
        Map attestation = provenance(candidate.file, bundle, repo, run)
        identity(attestation, expected)
        if (attestation.repository != repo) {
            throw new IllegalArgumentException('Provenance repository differs')
        }
        if (CandidateFiles.sha256(candidate.file) != hash) {
            throw new IllegalArgumentException('Candidate manifest changed during validation')
        }
        if (reuse) {
            if (CandidateFiles.sha256(reuse.file) != reuse.sha256 || CandidateFiles.sha256(reuse.previous) != review.previous) {
                throw new IllegalArgumentException('Acceptance review or prior manifest changed during verification')
            }
            expected.reused = [review_sha256: reuse.sha256, source_commit: prior.source_commit,
                               manifest_sha256: prior.manifest_sha256, bundle_sha256: prior.bundle_sha256]
        }
        expected + [targets: targets, provenance: attestation, releaseAcceptance: false]
    }

    private static String neoForgeRunner(String product) {
        product == 'lib' ? 'scripts/neoforge_library_smoke.py' : 'scripts/neoforge_smoke.py'
    }

    static boolean usesModernForgeRunner(Map specification, String product) {
        specification.buildProfile == 'forge-modern' ||
                (product == 'cbbg' && specification.buildProfile == 'neoforge-modern' &&
                        specification.renderer in ['gl3', 'blaze-texture-format', 'blaze-gpu-format'])
    }

    private static List<String> runtimeCommand(Map specification, String product, File manifest, String target,
                                               File results, File root) {
        if (usesModernForgeRunner(specification, product)) {
            return ['python3', new File(root, 'scripts/forge_modern_smoke.py').absolutePath,
                    '--candidate', manifest.absolutePath, '--target', target, '--results', results.absolutePath, 'verify']
        }
        switch (specification.loader) {
            case 'forge':
                return ['python3', new File(root, 'scripts/forge_smoke_matrix.py').absolutePath,
                        '--candidate', manifest.absolutePath, '--target', target, '--bundle', results.absolutePath]
            case 'neoforge':
                return ['python3', new File(root, neoForgeRunner(product)).absolutePath,
                        '--candidate', manifest.absolutePath, '--target', target, '--results', results.absolutePath, 'verify']
            default:
                return ['python3', new File(root, 'scripts/fabric_acceptance.py').absolutePath,
                        '--candidate', manifest.absolutePath, '--target', target, '--results', results.absolutePath]
        }
    }

    static void verifyNeoForgeRuntime(Map runtime, Map record, File root, String product = 'cbbg',
                                      String testedRunner = null) {
        verifyInstalledRuntime(runtime, record, root, product, neoForgeRunner(product), 'NeoForge', testedRunner)
    }

    private static void verifyInstalledRuntime(Map runtime, Map record, File root, String product,
                                               String runner, String loader, String testedRunner = null) {
        Map tests = record.client_tests as Map
        String contractRoot = product == 'lib' ? 'runtime-locks/lib' : 'runtime-locks'
        File contract = new File(root, "${contractRoot}/${record.id}-scenarios.json")
        String contractHash = CandidateFiles.sha256(contract)
        if (tests.contract.sha256 != contractHash) {
            throw new IllegalArgumentException(loader + ' candidate runtime contract differs from source')
        }
        identity(runtime, [candidate_sha256: record.artifact.sha256,
                           driver_sha256: tests.drivers.ordinary.sha256,
                           runner_sha256: testedRunner ?: CandidateFiles.sha256(new File(root, runner)),
                           contract_sha256: contractHash,
                           runtime_lock_sha256: tests.runtime_lock.sha256,
                           dependency_lock_sha256: tests.dependency_lock.sha256])
        if (product == 'lib') {
            identity(runtime, [launcher_sha256: CandidateFiles.sha256(new File(root, neoForgeRunner('cbbg'))),
                               window_launcher_sha256: CandidateFiles.sha256(new File(root, 'scripts/native_window_smoke.py'))])
        }
        Map scenarios = contract.withReader(UTF8) { CandidateFiles.parse(it) } as Map
        List expected = scenarios.profiles.collectMany { profile, settings ->
            settings.backends.collect { backend -> [backend, profile] }
        }
        if (runtime.smokeComplete != true || runtime.releaseAcceptance != false || !expected ||
                !(runtime.runs instanceof List) || runtime.runs.size() != expected.size() ||
                runtime.runs.collect { [it.backend, it.profile] }.toSet() != expected.toSet()) {
            throw new IllegalArgumentException(loader + ' candidate runtime matrix is incomplete')
        }
    }

    static Map publicationRequest(ReleaseIdentity identity, String body) {
        Map request = [draft: false, body: body]
        if (identity.product == 'lib') {
            request.make_latest = 'false'
        }
        request
    }

    static Map finalizeCandidate(File manifest, Map results, File sourceRoot, String repo, String tag,
                                  File notes, File output, boolean publish, Closure run, Map reuse = [:]) {
        repository(repo)
        if (manifest.name != CANDIDATE_FILE) {
            throw new IllegalArgumentException('Expected candidate.json')
        }
        outputGuard(manifest, output)
        CandidateManifest candidate = new CandidateManifest(manifest)
        Map<String, String> internalFiles = candidate.releaseFiles()
        if (candidate.data.release != tag) {
            throw new IllegalArgumentException('Requested release differs from candidate')
        }
        cleanSource(sourceRoot, candidate.data.commit as String, run)
        Map libraryDependencies = verifyLibraryDependencies(candidate, repo, sourceRoot, run)
        String body = notes.getText(UTF8)
        if (!body.trim()) {
            throw new IllegalArgumentException('Release notes are required')
        }
        Map validation = verify(candidate.file, results,
                new File(candidate.file.parentFile, PROVENANCE_FILE), sourceRoot, repo, run, reuse)
        String endpoint = REPOSITORIES_PATH + repo
        String tagEndpoint = endpoint + COMMITS_PATH + segment(TAG_REF_PREFIX + tag)
        String releaseEndpoint = endpoint + RELEASE_TAGS_PATH + segment(tag)
        if (api(tagEndpoint, sourceRoot, run).sha != candidate.data.commit) {
            throw new IllegalArgumentException('Release tag differs from candidate commit')
        }
        if (api(endpoint + '/immutable-releases', sourceRoot, run).enabled != true) {
            throw new IllegalArgumentException('Enable immutable releases before finalization')
        }
        Map release = releaseApi(releaseEndpoint, sourceRoot, run)
        String runId = candidateRunId(release.body as String)
        if (runId) {
            checkedCandidateRun(runId, repo, candidate.data.commit as String, tag, sourceRoot, run)
        }
        Map<String, String> files = runId ? publicFiles(candidate) : internalFiles
        if (runId) {
            body = body.stripTrailing() + '\n\n<!-- cbbg-candidate-run: ' + runId + ' -->\n'
        }
        Map snapshot = draftSnapshot(release, tag, files)
        File download = Files.createTempDirectory('cbbg-finalize-').toFile()
        try {
            downloadAssets(['gh', RELEASE, DOWNLOAD, tag, REPOSITORY_OPTION, repo, PATTERN_OPTION, '*'],
                    sourceRoot, download, run)
            if (localFiles(download) != files) {
                throw new IllegalArgumentException('Downloaded draft files differ from candidate')
            }
        } finally {
            removeTree(download)
        }
        if (draftSnapshot(releaseApi(releaseEndpoint, sourceRoot, run), tag, files) != snapshot) {
            throw new IllegalArgumentException('Draft changed during finalization checks')
        }
        checkFiles(candidate.file.parentFile, internalFiles)
        if (api(tagEndpoint, sourceRoot, run).sha != candidate.data.commit) {
            throw new IllegalArgumentException('Release tag changed during finalization checks')
        }
        Map report = [release: tag, repository: repo, source_commit: candidate.data.commit,
                       manifest_sha256: internalFiles[CANDIDATE_FILE], files: files, draft: snapshot,
                      validation: validation, library_dependencies: libraryDependencies, notes: body, published: false]
        CandidateFiles.writeNew(output, report)
        if (publish) {
            if (api(endpoint + '/immutable-releases', sourceRoot, run).enabled != true ||
                    api(tagEndpoint, sourceRoot, run).sha != candidate.data.commit) {
                throw new IllegalArgumentException('Release settings or tag changed before publication')
            }
            report.published = null
            overwrite(output, report)
            File request = File.createTempFile('cbbg-release-request-', '.json')
            try {
                request.setText(JsonOutput.toJson(publicationRequest(candidate.identity, body)), UTF8)
                try {
                    run(['gh', 'api', '--method', 'PATCH', endpoint + '/releases/' + snapshot.id,
                         '--input', request.absolutePath], sourceRoot)
                } catch (Exception error) {
                    throw new IllegalStateException('Publication outcome needs manual inspection; do not automatically retry', error)
                }
            } finally {
                request.delete()
            }
            Map published = releaseApi(releaseEndpoint, sourceRoot, run)
            if (published.id != snapshot.id || published.draft != false ||
                    published.immutable != true || published.body != body ||
                    api(tagEndpoint, sourceRoot, run).sha != candidate.data.commit ||
                    draftSnapshot(published + [draft: true], tag, files) != snapshot + [body: body]) {
                throw new IllegalStateException('Publication outcome needs manual inspection; do not automatically retry')
            }
            report.published = true
            report.url = published.html_url
            overwrite(output, report)
        }
        report
    }

    static Map verifyLibraryDependencies(CandidateManifest candidate, String repo, File source, Closure run,
                                         boolean allowDraft = false, boolean saveEvidence = false) {
        if (candidate.identity.product == 'lib') {
            return [:]
        }
        CoincidentalCompatibility.verifyCandidate(source, candidate)
        Map reports = [:]
        Map<File, Map> pendingEvidence = [:]
        List<String> kinds = [LIBRARY, LIBRARY_SOURCES, UTILITIES, UTILITIES_SOURCES]
        Map dependencies = candidate.records.findAll { id, record -> record.containsKey(LIBRARY) }
        dependencies.groupBy { id, record ->
            if (!(record.library_release instanceof String)) {
                throw new GradleException('CBBG finalization requires library_release for ' + id +
                        '. Record the published immutable lib/v<version> dependency before finalizing; draft library assets are only valid for candidates.')
            }
            if (kinds.any { !(record[it] instanceof Map) }) {
                throw new GradleException('Library dependency requires exact library and utility binary/source references for ' + id)
            }
            record.library_release
        }.each { tag, records ->
            ReleaseIdentity library = ReleaseIdentity.parse(tag as String)
            library.requireProduct('lib')
            String endpoint = REPOSITORIES_PATH + repo
            Map release = releaseApi(endpoint + RELEASE_TAGS_PATH + segment(library.tag), source, run)
            Map snapshot = allowDraft && release.draft == true
                    ? draftSnapshot(release, library.tag) : publishedSnapshot(release, library.tag)
            String tagEndpoint = endpoint + COMMITS_PATH + segment(TAG_REF_PREFIX + library.tag)
            String commit = api(tagEndpoint, source, run).sha as String
            CandidateFiles.releaseIdentity(library.tag, commit)
            List<Map> references = records.values().collectMany { record ->
                kinds.collect { record[it] as Map }
            }.unique(false)
            Set names = (references*.path + [PROVENANCE_FILE]) as Set
            if (!release.assets*.name.containsAll(names)) {
                throw new GradleException('Immutable library release ' + library.tag + ' is missing dependency assets for ' + records.keySet())
            }
            File download = Files.createTempDirectory('cbbg-library-release-').toFile()
            try {
                List<String> command = ['gh', RELEASE, DOWNLOAD, library.tag, REPOSITORY_OPTION, repo]
                names.each { command.addAll([PATTERN_OPTION, it as String]) }
                downloadAssets(command, source, download, run)
                references.each { reference ->
                    CandidateFiles.checked(download, reference)
                    Map remote = release.assets.find { it.name == reference.path } as Map
                    if (!(remote.digest in [null, SHA256_PREFIX + reference.sha256])) {
                        throw new GradleException('Published library asset digest differs: ' + reference.path)
                    }
                }
                File bundle = new File(download, PROVENANCE_FILE)
                String provenanceHash = CandidateFiles.sha256(bundle)
                Map remoteProvenance = release.assets.find { it.name == bundle.name } as Map
                if (!(remoteProvenance.digest in [null, SHA256_PREFIX + provenanceHash])) {
                    throw new GradleException('Published library provenance digest differs: ' + library.tag)
                }
                Object verified = null
                references.each { reference ->
                    File asset = CandidateFiles.checked(download, reference)
                    String hash = reference.sha256
                    if (!covers(verified, hash)) {
                        verified = verifySubject(asset, bundle, repo, commit, library.tag, source, run)
                        if (!covers(verified, hash)) {
                            throw new GradleException('Missing verified immutable library provenance: ' + asset.name)
                        }
                    }
                    CandidateFiles.checked(download, reference)
                }
                if (CandidateFiles.sha256(bundle) != provenanceHash ||
                        api(tagEndpoint, source, run).sha != commit ||
                        (allowDraft && release.draft == true
                                ? draftSnapshot(releaseApi(endpoint + RELEASE_TAGS_PATH + segment(library.tag), source, run), library.tag)
                                : publishedSnapshot(releaseApi(endpoint + RELEASE_TAGS_PATH + segment(library.tag), source, run), library.tag)) != snapshot) {
                    throw new GradleException('Library release or provenance changed during dependency verification: ' + library.tag)
                }
                records.each { id, record ->
                    if (record.containsKey('library_provenance') &&
                            (record.library_provenance.sha256 != provenanceHash || record.library_source_commit != commit)) {
                        throw new GradleException('Verified library provenance differs from the candidate dependency binding for ' + id)
                    }
                    reports[id] = [release: library.tag, source_commit: commit,
                                   artifact: record.library, sources: record.library_sources,
                                   utilities: record.utilities, utilities_sources: record.utilities_sources,
                                   provenance_sha256: provenanceHash]
                }
                if (saveEvidence) {
                    File saved = new File(candidate.file.parentFile, 'cbbg-lib-' + library.version + '-provenance.jsonl')
                    Map pending = pendingEvidence[saved]
                    if ((pending != null && pending.sha256 != provenanceHash) ||
                            (saved.exists() && CandidateFiles.sha256(saved) != provenanceHash)) {
                        throw new GradleException('Conflicting library provenance file: ' + saved.name)
                    }
                    if (pending == null) {
                        pending = [bytes: bundle.bytes, sha256: provenanceHash, targets: []]
                        pendingEvidence[saved] = pending
                    }
                    pending.targets.addAll(records.keySet())
                }
            } finally {
                removeTree(download)
            }
        }
        // Keep the candidate retryable if any target rejects the library release.
        Map<File, Map> references = pendingEvidence.collectEntries { File saved, Map pending ->
            if (!saved.exists()) {
                def staged = Files.createTempFile(saved.parentFile.toPath(), '.library-provenance-', '.jsonl')
                try {
                    Files.write(staged, pending.bytes as byte[])
                    if (CandidateFiles.sha256(staged.toFile()) != pending.sha256) {
                        throw new GradleException('Library provenance changed during verification: ' + saved.name)
                    }
                    Files.move(staged, saved.toPath())
                } finally {
                    Files.deleteIfExists(staged)
                }
            }
            Map reference = CandidateFiles.reference(candidate.file.parentFile, saved.name)
            if (reference.sha256 != pending.sha256) {
                throw new GradleException('Conflicting library provenance file: ' + saved.name)
            }
            [(saved): reference]
        }
        pendingEvidence.each { saved, pending ->
            pending.targets.each { id ->
                Map record = candidate.records[id] as Map
                record.library_provenance = new LinkedHashMap(references[saved])
                record.library_source_commit = reports[id].source_commit
            }
        }
        reports
    }

    static Map preparePublication(String tag, String repo, File sourceRoot, File assets, File output,
                                  File githubOutput, String services, Closure run, Closure fetch = null,
                                  boolean dryRun = false, Map selection = [:], Map verifiedDraft = null) {
        repository(repo)
        ReleaseIdentity.parse(tag).requireProduct('cbbg')
        File source = sourceRoot.canonicalFile
        File assetDir = assets.canonicalFile
        File metadataFile = output.canonicalFile
        if (assetDir.exists() || metadataFile.exists() ||
                metadataFile.toPath().startsWith(assetDir.toPath()) ||
                assetDir.toPath().startsWith(source.toPath())) {
            throw new IllegalArgumentException('Use new output and asset paths outside source checkout')
        }
        String commit = sourceCommit(source, run)
        CandidateFiles.releaseIdentity(tag, commit)
        cleanSource(source, commit, run)
        String localTag = run(['git', REV_PARSE, VERIFY_OPTION,
                TAG_REF_PREFIX + tag + PEEL_TO_COMMIT], source).trim()
        if (localTag != commit) {
            throw new IllegalArgumentException('Source checkout differs from selected tag')
        }
        String endpoint = REPOSITORIES_PATH + repo
        String tagEndpoint = endpoint + COMMITS_PATH + segment(TAG_REF_PREFIX + tag)
        String releaseEndpoint = endpoint + RELEASE_TAGS_PATH + segment(tag)
        if (api(tagEndpoint, source, run).sha != commit) {
            throw new IllegalArgumentException(TAG_MISMATCH_MESSAGE)
        }
        Map published = verifiedDraft != null ? verifiedDraft : releaseApi(releaseEndpoint, source, run)
        String candidateRun = candidateRunId(published.body as String)
        boolean draft = published.draft == true && dryRun
        if (verifiedDraft != null && (!draft || !candidateRun)) {
            throw new IllegalArgumentException('A verified draft requires a dry run and a candidate workflow')
        }
        Map snapshot = draft ? draftSnapshot(published, tag, null) : publishedSnapshot(published, tag)
        assetDir.mkdirs()
        if (candidateRun) {
            checkedCandidateRun(candidateRun, repo, commit, tag, source, run)
            downloadAssets(['gh', 'run', DOWNLOAD, candidateRun, REPOSITORY_OPTION, repo, '--name', 'cbbg-candidate'],
                    source, assetDir, run)
        } else {
            downloadAssets(['gh', RELEASE, DOWNLOAD, tag, REPOSITORY_OPTION, repo, PATTERN_OPTION, '*'],
                    source, assetDir, run)
        }
        File manifest = new File(assetDir, CANDIDATE_FILE)
        CandidateManifest candidate = new CandidateManifest(manifest)
        Map<String, String> files = candidate.releaseFiles()
        if (candidate.data.release != tag || candidate.data.commit != commit) {
            throw new IllegalArgumentException('Published candidate differs from selected release or source')
        }
        Map<String, String> releaseFiles = candidateRun ? publicFiles(candidate) : files
        if (draft) {
            draftSnapshot(published, tag, releaseFiles)
            if (verifiedDraft != null && snapshot.assets.values().any { !it.digest }) {
                throw new IllegalArgumentException('Missing verified draft asset digest')
            }
        }
        else {
            publishedSnapshot(published, tag, releaseFiles)
        }
        if (localFiles(assetDir) != files || assetDir.listFiles().size() != files.size()) {
            throw new IllegalArgumentException('Downloaded candidate files differ from candidate')
        }
        // Preflight always compares the downloaded public bytes. Immutable retries can use
        // GitHub's complete digest set, checked against this freshly downloaded candidate above.
        // For a workflow draft the isolated reader has already hashed each public file.
        if (verifiedDraft == null && candidateRun && (!selection || draft || snapshot.assets.containsValue(null))) {
            File publicDir = Files.createTempDirectory('cbbg-public-assets-').toFile()
            try {
                downloadAssets(['gh', RELEASE, DOWNLOAD, tag, REPOSITORY_OPTION, repo, PATTERN_OPTION, '*'],
                        source, publicDir, run)
                if (localFiles(publicDir) != releaseFiles) {
                    throw new IllegalArgumentException('Downloaded release assets differ from candidate')
                }
            } finally {
                removeTree(publicDir)
            }
        }
        provenance(manifest, new File(assetDir, PROVENANCE_FILE), repo, run)
        if (!draft) {
            verifyLibraryDependencies(candidate, repo, source, run)
        }
        Map metadata = Publication.resolve(Publication.metadata(manifest, source, snapshot.body as String),
                                            services, fetch)
        // The isolated reader compares the live draft again after all dry-run jobs.
        Map current = verifiedDraft != null ? verifiedDraft : releaseApi(releaseEndpoint, source, run)
        if (api(tagEndpoint, source, run).sha != commit ||
                (draft ? draftSnapshot(current, tag, releaseFiles) : publishedSnapshot(current, tag, releaseFiles)) != snapshot) {
            throw new IllegalArgumentException('Release changed during preflight')
        }
        if (draft) {
            metadata.dry_run_only = true
        }
        cleanSource(source, commit, run)
        if (assetDir.listFiles().size() != files.size()) {
            throw new IllegalArgumentException('Candidate directory changed during preflight')
        }
        checkFiles(assetDir, files)
        writePublication(metadata, metadataFile, githubOutput, assetDir, candidate.specifications, selection)
    }

    static Map prepareLegacyPublication(String tag, String repo, File sourceRoot, File assets,
                                        File output, File githubOutput, String services,
                                        Closure run, Closure fetch = null, Map selection = [:]) {
        repository(repo)
        File source = sourceRoot.canonicalFile
        File assetDir = assets.canonicalFile
        File metadataFile = output.canonicalFile
        if (assetDir.exists() || metadataFile.exists() ||
                metadataFile.toPath().startsWith(assetDir.toPath()) ||
                assetDir.toPath().startsWith(source.toPath())) {
            throw new IllegalArgumentException('Use new output and asset paths outside source checkout')
        }
        Properties properties = new Properties()
        new File(source, 'gradle.properties').withInputStream { properties.load(it) }
        String version = properties.getProperty('mod_version')
        String minecraft = properties.getProperty('minecraft_version')
        String archive = properties.getProperty('archives_base_name')
        if (!version || !minecraft || !archive || !(minecraft ==~ /[0-9A-Za-z][0-9A-Za-z.-]*/) ||
                !(archive ==~ /[0-9A-Za-z][0-9A-Za-z._-]*/)) {
            throw new IllegalArgumentException('Incomplete legacy release properties')
        }
        String commit = sourceCommit(source, run)
        if (!(version ==~ /[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.-]+)?/) ||
                tag != 'v' + version + '+mc' + minecraft) {
            throw new IllegalArgumentException('Legacy release tag differs from source properties')
        }
        cleanSource(source, commit, run)
        if (run(['git', REV_PARSE, VERIFY_OPTION, TAG_REF_PREFIX + tag + PEEL_TO_COMMIT], source).trim() != commit) {
            throw new IllegalArgumentException('Source checkout differs from selected tag')
        }
        String endpoint = REPOSITORIES_PATH + repo
        String tagEndpoint = endpoint + COMMITS_PATH + segment(TAG_REF_PREFIX + tag)
        String releaseEndpoint = endpoint + RELEASE_TAGS_PATH + segment(tag)
        if (api(tagEndpoint, source, run).sha != commit) {
            throw new IllegalArgumentException(TAG_MISMATCH_MESSAGE)
        }
        boolean prerelease = version.contains('-')
        Map published = releaseApi(releaseEndpoint, source, run)
        Map snapshot = publishedSnapshot(published, tag, null, prerelease)
        String base = archive + '-' + version + '+mc' + minecraft
        String artifactName = base + '.jar'
        String sourcesName = base + '-sources.jar'
        Set<String> expectedNames = [artifactName, sourcesName] as Set
        if (!snapshot.assets.keySet().containsAll(expectedNames)) {
            throw new IllegalArgumentException('Published legacy assets differ from expected jars')
        }
        assetDir.mkdirs()
        downloadAssets(['gh', RELEASE, DOWNLOAD, tag, REPOSITORY_OPTION, repo,
                        PATTERN_OPTION, artifactName, PATTERN_OPTION, sourcesName], source, assetDir, run)
        Map<String, String> downloaded = localFiles(assetDir)
        if (downloaded.keySet() != expectedNames ||
                assetDir.listFiles().size() != downloaded.size() ||
                expectedNames.any { name -> snapshot.assets[name] != null &&
                        snapshot.assets[name] != SHA256_PREFIX + downloaded[name] }) {
            throw new IllegalArgumentException('Downloaded legacy assets differ from release')
        }
        Map metadata = Publication.resolve(
                LegacyPublication.metadata(source, tag, snapshot.body as String, prerelease, assetDir, commit),
                services, fetch)
        if (api(tagEndpoint, source, run).sha != commit ||
                publishedSnapshot(releaseApi(releaseEndpoint, source, run), tag, null, prerelease) != snapshot ||
                localFiles(assetDir) != downloaded) {
            throw new IllegalArgumentException('Published legacy release changed during preflight')
        }
        cleanSource(source, commit, run)
        Map specs = [(metadata.records[0].targets[0]): [java: LegacyPublication.javaVersion(source)]]
        writePublication(metadata, metadataFile, githubOutput, assetDir, specs, selection)
    }

    private static Map writePublication(Map metadata, File output, File githubOutput, File assets,
                                        Map specifications, Map selection) {
        CandidateFiles.writeNew(output, metadata)
        String digest = CandidateFiles.sha256(output)
        if (selection && (!selection.target || digest != selection.digest)) {
            throw new IllegalArgumentException('Publication differs from preflight. Dispatch a new preflight before uploading.')
        }
        String values = matrixValue(metadata) + 'digest=' + digest + '\n'
        if (selection || metadata.records.size() == 1) {
            List records = selection ? metadata.records.findAll { it.targets[0] == selection.target } : metadata.records
            if (records.size() != 1 || !specifications[records[0].targets[0]]) {
                throw new IllegalArgumentException('Expected one artifact owner publication record for selected target')
            }
            Map record = records[0]
            values += githubValues(record, specifications[record.targets[0]],
                    CandidateFiles.checked(assets, record.artifact as Map),
                    CandidateFiles.checked(assets, record.sources as Map))
        }
        githubOutput.append(values, UTF8)
        metadata
    }

    static Map selectPublication(String tag, String repo, File sourceRoot, File assets,
                                 File metadataFile, String target, File githubOutput, Closure run,
                                 Closure fetch = null, String services = 'both') {
        repository(repo)
        String hash = CandidateFiles.sha256(metadataFile)
        Object value = CandidateFiles.read(metadataFile)
        if (!(value instanceof Map)) {
            throw new IllegalArgumentException('Invalid publishing metadata')
        }
        Map metadata = (Map) value
        String commit = sourceCommit(sourceRoot, run)
        cleanSource(sourceRoot, commit, run)
        if (metadata.release != tag || metadata.source_commit != commit ||
                run(['git', REV_PARSE, VERIFY_OPTION, TAG_REF_PREFIX + tag + PEEL_TO_COMMIT], sourceRoot).trim() != commit) {
            throw new IllegalArgumentException('Publishing metadata differs from selected tag or source')
        }
        String endpoint = REPOSITORIES_PATH + repo
        String tagEndpoint = endpoint + COMMITS_PATH + segment(TAG_REF_PREFIX + tag)
        String releaseEndpoint = endpoint + RELEASE_TAGS_PATH + segment(tag)
        if (api(tagEndpoint, sourceRoot, run).sha != commit) {
            throw new IllegalArgumentException(TAG_MISMATCH_MESSAGE)
        }
        Map release = releaseApi(releaseEndpoint, sourceRoot, run)
        boolean draft = metadata.dry_run_only == true
        Map files
        Map specification
        Map expected
        Map snapshot
        if (metadata.legacy == true) {
            if (draft) {
                throw new IllegalArgumentException('Legacy draft publication is unsupported')
            }
            // LegacyPublication validates historical tag syntax and its prerelease flag below.
            snapshot = publishedSnapshot(release, tag, null, release.prerelease as Boolean)
            expected = LegacyPublication.metadata(sourceRoot, tag, snapshot.body as String,
                    release.prerelease as boolean, assets, commit)
            files = expected.records[0].subMap([ARTIFACT, SOURCES]).values().collectEntries {
                [(it.path): it.sha256]
            }
            if (files.any { name, digest -> !snapshot.assets.containsKey(name) ||
                    !(snapshot.assets[name] in [null, SHA256_PREFIX + digest]) }) {
                throw new IllegalArgumentException('Legacy assets differ from immutable release')
            }
            specification = [java: LegacyPublication.javaVersion(sourceRoot)]
        } else {
            CandidateManifest candidate = new CandidateManifest(new File(assets, CANDIDATE_FILE))
            files = candidate.releaseFiles()
            if (candidate.data.release != tag || candidate.data.commit != commit) {
                throw new IllegalArgumentException('Candidate differs from selected tag or source')
            }
            Map releasedFiles = candidateRunId(release.body as String) ? publicFiles(candidate) : files
            snapshot = draft ? draftSnapshot(release, tag, releasedFiles) : publishedSnapshot(release, tag, releasedFiles)
            provenance(candidate.file, new File(assets, PROVENANCE_FILE), repo, run)
            expected = Publication.metadata(candidate.file, sourceRoot, snapshot.body as String)
            specification = candidate.specifications[target]
        }
        expected = Publication.resolve(expected, services, fetch)
        if (draft) {
            expected.dry_run_only = true
        }
        if (metadata != expected || localFiles(assets) != files || assets.listFiles().size() != files.size()) {
            throw new IllegalArgumentException('Publishing metadata or assets differ from checked release')
        }
        List<Map> matches = metadata.records.findAll { it.targets[0] == target }
        if (matches.size() != 1 || specification == null) {
            throw new IllegalArgumentException('Expected one artifact owner publication record for selected target')
        }
        Map current = releaseApi(releaseEndpoint, sourceRoot, run)
        Map selectedFiles = metadata.legacy == true ? null :
                (candidateRunId(release.body as String) ? publicFiles(new CandidateManifest(new File(assets, CANDIDATE_FILE))) : files)
        Map currentSnapshot = draft ? draftSnapshot(current, tag, selectedFiles) :
                publishedSnapshot(current, tag, selectedFiles,
                        metadata.legacy == true ? release.prerelease as Boolean : null)
        if (api(tagEndpoint, sourceRoot, run).sha != commit || currentSnapshot != snapshot ||
                CandidateFiles.sha256(metadataFile) != hash) {
            throw new IllegalArgumentException('Release or publishing metadata changed during selection')
        }
        checkFiles(assets, files)
        cleanSource(sourceRoot, commit, run)
        Map record = matches[0]
        githubOutput.append(githubValues(record, specification,
                CandidateFiles.checked(assets, record.artifact as Map),
                CandidateFiles.checked(assets, record.sources as Map)), UTF8)
        record
    }

    private static String matrixValue(Map metadata) {
        'matrix=' + JsonOutput.toJson([target: metadata.records.collect { it.targets[0] }]) + '\n'
    }

    private static void identity(Map report, Map expected, String target = null) {
        expected.each { key, value ->
            if (report[key] != value) {
                throw new IllegalArgumentException('Validation result differs from candidate: ' + key)
            }
        }
        if (target != null && report.target != target) {
            throw new IllegalArgumentException('Validation result differs from selected target: ' + target)
        }
    }

    private static void stable(File file, String hash, File bundle, String bundleHash) {
        if (CandidateFiles.sha256(file) != hash || CandidateFiles.sha256(bundle) != bundleHash) {
            throw new IllegalArgumentException('Candidate or attestation bundle changed during verification')
        }
    }

    private static void repository(String repo) {
        if (!(repo ==~ /[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+/)) {
            throw new IllegalArgumentException('Expected repository owner/name')
        }
    }

    private static String sourceCommit(File root, Closure run) {
        String commit = run(['git', REV_PARSE, 'HEAD'], root).trim()
        if (!(commit ==~ /[0-9a-f]{40}/)) {
            throw new IllegalArgumentException('Invalid source commit')
        }
        commit
    }

    private static void cleanSource(File root, String commit, Closure run) {
        if (sourceCommit(root, run) != commit ||
                run(['git', 'status', '--porcelain', '--untracked-files=all',
                     '--', '.', ':(top,exclude)docs/**'], root).trim()) {
            throw new IllegalArgumentException('Use a clean source checkout at the candidate commit')
        }
    }

    private static Map api(String endpoint, File cwd, Closure run) {
        Object parsed = CandidateFiles.parse(new StringReader(run(['gh', 'api', endpoint], cwd) as String))
        if (!(parsed instanceof Map)) {
            throw new IllegalArgumentException('Invalid GitHub API response')
        }
        parsed as Map
    }

    private static Map releaseApi(String endpoint, File cwd, Closure run) {
        try {
            return api(endpoint, cwd, run)
        } catch (GradleException error) {
            if (!error.message?.contains('HTTP 404')) {
                throw error
            }
        }
        String marker = RELEASE_TAGS_PATH
        int split = endpoint.indexOf(marker)
        if (split < 0) {
            throw new IllegalArgumentException('Invalid release endpoint')
        }
        String tag = java.net.URLDecoder.decode(endpoint.substring(split + marker.length()), UTF8)
        String repo = endpoint.substring(0, split)
        for (int page = 1; ; page++) {
            Object parsed = CandidateFiles.parse(new StringReader(run(
                    ['gh', 'api', repo + '/releases?per_page=100&page=' + page], cwd) as String))
            if (!(parsed instanceof List) || parsed.any { !(it instanceof Map) }) {
                throw new IllegalArgumentException('Invalid GitHub releases response')
            }
            List matches = parsed.findAll { it.tag_name == tag }
            if (matches.size() != 0) {
                if (matches.size() != 1) {
                    throw new IllegalArgumentException('Duplicate releases for tag')
                }
                return matches[0] as Map
            }
            if (parsed.size() < 100) {
                break
            }
        }
        throw new IllegalArgumentException('Release not found for tag: ' + tag + '. Check the exact GitHub release tag, including any + character. Create its draft with the Release workflow before running publication tasks.')
    }

    private static String segment(String value) {
        java.net.URLEncoder.encode(value, UTF8)
    }

    private static Map draftSnapshot(Map release, String tag, Map files = null) {
        if (release.tag_name != tag || release.draft != true ||
                release.prerelease != CandidateFiles.prerelease(tag) ||
                !(release.id instanceof Integer || release.id instanceof Long ||
                        release.id instanceof BigInteger) || release.id <= 0 ||
                !(release.assets instanceof List)) {
            throw new IllegalArgumentException("Expected selected draft and release channel for ${tag}; received tag=${release.tag_name}, draft=${release.draft}, prerelease=${release.prerelease}. checkRelease and publishRelease require an unpublished draft whose prerelease flag matches its tag.")
        }
        Map assets = [:]
        release.assets.each { asset ->
            if (!(asset instanceof Map) || !(asset.name instanceof String) || !asset.name ||
                    asset.name in ['.', '..'] || asset.name.contains('/') || asset.name.contains('\\') ||
                    assets.containsKey(asset.name) || asset.state != 'uploaded') {
                throw new IllegalArgumentException('Duplicate or incomplete draft asset')
            }
            assets[asset.name] = asset.subMap(['id', 'size', 'digest', 'updated_at'])
        }
        if (files != null && (assets.keySet() != files.keySet() ||
                files.any { name, hash -> !(assets[name].digest in [null, SHA256_PREFIX + hash]) })) {
            throw new IllegalArgumentException('Draft assets differ from candidate')
        }
        [id: release.id, tag: tag, assets: assets, name: release.name,
         body: release.body, prerelease: release.prerelease]
    }

    private static Map publishedSnapshot(Map release, String tag, Map files = null,
                                         Boolean expectedPrerelease = null) {
        if (release.tag_name != tag || release.draft != false ||
                release.prerelease != (expectedPrerelease == null ? CandidateFiles.prerelease(tag) : expectedPrerelease) ||
                release.immutable != true ||
                !(release.body instanceof String) || !release.body.trim() ||
                !(release.assets instanceof List)) {
            throw new IllegalArgumentException("Expected immutable published release in selected channel for ${tag}; received tag=${release.tag_name}, draft=${release.draft}, immutable=${release.immutable}, prerelease=${release.prerelease}. Finish acceptance and publish the GitHub release with immutable releases enabled before uploading to mod platforms; use dry_run=true to check a draft.")
        }
        Map assets = [:]
        release.assets.each { asset ->
            String name = asset.name
            if (!(name instanceof String) || !name || name in ['.', '..'] ||
                    name.contains('/') || name.contains('\\') ||
                    assets.containsKey(name) || asset.state != 'uploaded') {
                throw new IllegalArgumentException('Duplicate, unsafe, or incomplete release asset')
            }
            assets[name] = asset.digest
        }
        if (files != null && (assets.keySet() != files.keySet() ||
                files.any { name, hash -> !(assets[name] in [null, SHA256_PREFIX + hash]) })) {
            throw new IllegalArgumentException('Published assets differ from candidate')
        }
        [id: release.id, body: release.body, assets: assets]
    }

    static Map<String, String> publicFiles(CandidateManifest candidate) {
        Map<String, String> files = [:]
        List<String> kinds = [ARTIFACT, SOURCES]
        if (candidate.identity.product == 'lib' || !candidate.data.containsKey('product')) {
            kinds += [UTILITIES, UTILITIES_SOURCES]
        }
        candidate.records.values().each { record ->
            kinds.each { kind ->
                Map reference = record[kind] as Map
                if (reference != null) {
                    String name = reference.path
                    String hash = reference.sha256
                    if (files.containsKey(name) && files[name] != hash) {
                        throw new IllegalArgumentException('Conflicting public filename: ' + name)
                    }
                    files[name] = hash
                }
            }
        }
        files[PROVENANCE_FILE] = CandidateFiles.sha256(new File(candidate.file.parentFile, PROVENANCE_FILE))
        String list = files.keySet().sort().collect { files[it] + '  ' + it }.join('\n') + '\n'
        files.SHA256SUMS = MessageDigest.getInstance('SHA-256').digest(list.getBytes(UTF8)).encodeHex().toString()
        files
    }

    static Map<String, String> preparePublicAssets(File manifest, File destination) {
        CandidateManifest candidate = new CandidateManifest(manifest)
        candidate.releaseFiles()
        File output = destination.canonicalFile
        outputGuard(candidate.file, output)
        Map<String, String> files = publicFiles(candidate)
        if (!output.mkdirs()) {
            throw new IllegalArgumentException('Could not create public asset directory')
        }
        try {
            files.each { name, hash ->
                if (name != CHECKSUMS_FILE) {
                    File source = new File(candidate.file.parentFile, name)
                    Files.copy(source.toPath(), new File(output, name).toPath())
                }
            }
            new File(output, CHECKSUMS_FILE).setText(files.keySet().findAll { it != CHECKSUMS_FILE }
                    .sort().collect { files[it] + '  ' + it }.join('\n') + '\n', UTF8)
            if (localFiles(output) != files) {
                throw new IllegalArgumentException('Public assets changed during preparation')
            }
        } catch (Exception error) {
            removeTree(output)
            throw error
        }
        files
    }

    private static String candidateRunId(String body) {
        if (body == null) {
            return null
        }
        def match = body =~ /<!-- cbbg-candidate-run: ([1-9][0-9]*) -->/
        if (!match.find()) {
            return null
        }
        String id = match.group(1)
        if (match.find()) {
            throw new IllegalArgumentException('Duplicate candidate run reference')
        }
        id
    }

    private static void checkedCandidateRun(String id, String repo, String commit, String tag, File source, Closure run) {
        Map result = api(REPOSITORIES_PATH + repo + '/actions/runs/' + id, source, run)
        String workflow = '.github/workflows/release.yml'
        if (result.head_sha != commit || result.event != 'workflow_dispatch' ||
                result.conclusion != 'success' ||
                !(result.path in [workflow, workflow + '@' + tag, workflow + '@refs/tags/' + tag])) {
            throw new IllegalArgumentException('Candidate run differs from selected release')
        }
    }

    private static Map<String, String> localFiles(File directory) {
        Map<String, String> files = [:]
        directory.listFiles().each { file ->
            if (file.isFile() && !Files.isSymbolicLink(file.toPath())) {
                files[file.name] = CandidateFiles.sha256(file)
            }
        }
        files
    }

    private static void checkFiles(File directory, Map files) {
        if (files.any { name, hash -> CandidateFiles.sha256(new File(directory, name)) != hash }) {
            throw new IllegalArgumentException('Local candidate changed during checks')
        }
    }

    private static void outputGuard(File manifest, File output) {
        if (output.exists() || output.canonicalFile.toPath().startsWith(manifest.parentFile.canonicalFile.toPath())) {
            throw new IllegalArgumentException('Use a new output file outside candidate directory')
        }
    }

    private static void overwrite(File output, Map report) {
        output.setText(JsonOutput.prettyPrint(JsonOutput.toJson(report)) + '\n', UTF8)
    }

    private static void removeTree(File root) {
        Files.walk(root.toPath()).withCloseable { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }

    private static String githubValues(Map record, Map specification, File artifact, File sources) {
        Map curseforge = record.curseforge
        Map values = [target: record.targets[0], java: specification.java.toString(),
                      artifact: artifact.absolutePath, sources: sources.absolutePath,
                      cf_project_id: curseforge.project_id,
                      cf_game_versions: curseforge.game_versions?.join(',') ?: '',
                      cf_display_name: curseforge.display_name,
                      cf_release_type: curseforge.release_type,
                      cf_relations: curseforge.relations, cf_changelog: curseforge.changelog]
        values.evidence = record.evidence
                ? CandidateFiles.checked(artifact.parentFile, record.evidence as Map).absolutePath : ''
        [UTILITIES, UTILITIES_SOURCES, LIBRARY, LIBRARY_SOURCES].each { kind ->
            values[kind] = record[kind]
                    ? CandidateFiles.checked(artifact.parentFile, record[kind] as Map).absolutePath : ''
        }
        values.collect { key, value ->
            String text = value.toString()
            if (text.contains('\n') || text.contains('\r')) {
                String marker = 'EOF_' + UUID.randomUUID().toString().replace('-', '')
                return key + '<<' + marker + '\n' + text + '\n' + marker
            }
            key + '=' + text
        }.join('\n') + '\n'
    }
}
