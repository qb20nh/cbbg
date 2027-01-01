package cbbg.gradle

import groovy.json.JsonOutput
import org.gradle.api.GradleException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import static org.junit.jupiter.api.Assertions.*

class ReleaseChecksTest {
    @TempDir File directory

    @Test
    void retriesOnlyTransientDownloadErrorsWithBoundedBackoff() {
        ['HTTP 500', 'HTTP 502', 'HTTP 503', 'HTTP 504', 'HTTP 401', 'HTTP 403', 'HTTP 404',
         'HTTP 501', 'checksum mismatch', 'asset 500 missing'].each { reason ->
            List delays = []
            int calls = 0
            Closure failDownload = { command, cwd ->
                calls++
                File output = new File(command[command.indexOf('--dir') + 1])
                new File(output, 'partial').text = 'incomplete'
                throw new GradleException('gh failed: ' + reason)
            }
            GradleException failure = assertThrows(GradleException) {
                ReleaseChecks.downloadAssets(['gh', 'run', 'download', '42'], directory, directory,
                        failDownload, { delays << it })
            }
            assertEquals('gh failed: ' + reason, failure.message)
            assertEquals(reason in ['HTTP 500', 'HTTP 502', 'HTTP 503', 'HTTP 504'] ? [1000L, 2000L] : [], delays)
            assertEquals(delays.size() + 1, calls)
            assertEquals(0, directory.list().length)
        }
    }

    private static List attestation(String hash) {
        [[verificationResult: [statement: [predicateType: 'https://slsa.dev/provenance/v1',
                subject: [[digest: [sha256: hash]]]]]]]
    }

    private static Closure runFor(Map fixture, List<List<String>> commands, boolean published = false) {
        Map<String, String> files = new CandidateManifest(fixture.file).releaseFiles()
        Map release = [id: 4_294_967_297L, tag_name: fixture.manifest.release, draft: !published,
                       prerelease: false, immutable: published, name: 'Release',
                       body: 'Release notes', html_url: 'https://example.invalid/release',
                       assets: files.collect { name, hash ->
                           [name: name, state: 'uploaded', id: 1, size: 1,
                            digest: 'sha256:' + hash, updated_at: 'now']
                       }]
        return { List<String> command, File cwd ->
            commands << command
            if (command[0] == 'python3') {
                return JsonOutput.toJson([target: command[command.indexOf('--target') + 1],
                        manifest_sha256: CandidateFiles.sha256(fixture.file),
                        source_commit: fixture.manifest.commit, release: fixture.manifest.release,
                        runs: [[raw: 'preserved']], releaseAcceptance: false])
            }
            if (command.take(3) == ['gh', 'attestation', 'verify']) {
                String hash = CandidateFiles.sha256(new File(command[3]))
                return JsonOutput.toJson(attestation(hash))
            }
            if (command.take(3) == ['gh', 'release', 'download']) {
                File target = new File(command[command.indexOf('--dir') + 1])
                fixture.bundle.listFiles().each { file ->
                    new File(target, file.name).bytes = file.bytes
                }
                return ''
            }
            if (command.take(2) == ['gh', 'api']) {
                String endpoint = command[2]
                if (endpoint.endsWith('/immutable-releases')) {
                    return JsonOutput.toJson([enabled: true])
                }
                if (endpoint.contains('/commits/')) {
                    return JsonOutput.toJson([sha: fixture.manifest.commit])
                }
                if (endpoint.contains('/releases/tags/')) {
                    return JsonOutput.toJson(release)
                }
            }
            if (command.take(3) == ['git', 'rev-parse', 'HEAD'] ||
                    command.take(3) == ['git', 'rev-parse', '--verify']) {
                return fixture.manifest.commit + '\n'
            }
            if (command.take(2) == ['git', 'status']) {
                return ''
            }
            throw new AssertionError('Unexpected command: ' + command)
        }
    }

    @Test void mainFinalizationPinsLibraryFilesToTheirOwnPublishedProvenance() {
        Map fixture = CandidateFixture.create(directory)
        CandidateFixture.utilities(fixture)
        fixture.manifest.product = 'cbbg'
        ['artifact': 'library', 'sources': 'library_sources'].each { sourceKind, libraryKind ->
            File libraryFile = new File(fixture.bundle, 'library-' + fixture.record[sourceKind].path)
            libraryFile.bytes = new File(fixture.bundle, fixture.record[sourceKind].path).bytes
            fixture.record[libraryKind] = CandidateFiles.reference(fixture.bundle, libraryFile.name)
        }
        fixture.record.library_release = 'lib/v1.0.0'
        fixture.file.text = JsonOutput.toJson(fixture.manifest)
        Map dependency = [release: 'lib/v1.0.0', commit: 'b' * 40]
        // Match the public library release shape: no candidate manifest or evidence ZIP.
        new File(fixture.bundle, 'provenance.jsonl').text = '{}\n'
        List<String> names = [fixture.record.library.path, fixture.record.library_sources.path,
                              fixture.record.utilities.path, fixture.record.utilities_sources.path, 'provenance.jsonl']
        List commands = []
        boolean wrongSubject = false
        boolean draftLibrary = false
        boolean changedTag = false
        int tagCalls = 0
        boolean wrongDigest = false
        boolean draftFallback = false
        Closure run = { List<String> command, File cwd ->
            commands << command
            if (command.take(2) == ['gh', 'api']) {
                if (command[2].contains('/commits/')) {
                    tagCalls++
                    return JsonOutput.toJson([sha: changedTag && tagCalls % 2 == 0 ? 'c' * 40 : dependency.commit])
                }
                if (draftFallback && command[2].contains('/releases/tags/')) {
                    throw new GradleException('gh: Not Found (HTTP 404)')
                }
                Map release = [id: 17, tag_name: dependency.release, draft: draftLibrary, immutable: !draftLibrary,
                        prerelease: false, body: 'Library notes', assets: names.collect { name ->
                            [name: name, state: 'uploaded', digest: 'sha256:' + (wrongDigest ? '0' * 64 : CandidateFiles.sha256(new File(fixture.bundle, name)))]
                        }]
                return JsonOutput.toJson(command[2].contains('/releases?') ? [release] : release)
            }
            if (command.take(3) == ['gh', 'release', 'download']) {
                File output = new File(command[command.indexOf('--dir') + 1])
                assertFalse(command.any { it.endsWith('-evidence.zip') })
                assertFalse(command.contains('candidate.json'))
                names.each { new File(output, it).bytes = new File(fixture.bundle, it).bytes }
                return ''
            }
            if (command.take(3) == ['gh', 'attestation', 'verify']) {
                assertEquals('refs/tags/' + dependency.release, command[command.indexOf('--source-ref') + 1])
                assertEquals(dependency.commit, command[command.indexOf('--source-digest') + 1])
                return JsonOutput.toJson(attestation(wrongSubject ? '0' * 64 : CandidateFiles.sha256(new File(command[3]))))
            }
            throw new AssertionError('Unexpected command: ' + command)
        }
        CandidateManifest candidate = new CandidateManifest(fixture.file)
        int attempts = 0
        Map report = ReleaseChecks.verifyLibraryDependencies(candidate, 'owner/repo', fixture.root) { command, cwd ->
            if (command.take(3) == ['gh', 'release', 'download']) {
                File output = new File(command[command.indexOf('--dir') + 1])
                assertEquals(0, output.list().length)
                if (++attempts == 1) {
                    new File(output, names.first()).text = 'partial'
                    throw new GradleException('gh failed: HTTP 500 (https://api.github.com/repos/owner/repo/releases/assets/42)')
                }
            }
            run(command, cwd)
        }
        assertEquals(2, attempts)
        assertEquals(dependency.commit, report[fixture.target.id].source_commit)
        assertEquals(4, commands.count { it.take(3) == ['gh', 'attestation', 'verify'] })
        int corruptDownloads = 0
        GradleException mismatch = assertThrows(GradleException) {
            ReleaseChecks.verifyLibraryDependencies(candidate, 'owner/repo', fixture.root) { command, cwd ->
                String result = run(command, cwd)
                if (command.take(3) == ['gh', 'release', 'download']) {
                    corruptDownloads++
                    File output = new File(command[command.indexOf('--dir') + 1])
                    new File(output, names.first()).text = 'corrupt'
                }
                result
            }
        }
        assertTrue(mismatch.message.contains('Changed or invalid candidate file'))
        assertEquals(1, corruptDownloads)
        int verifications = 0
        ReleaseChecks.verifyLibraryDependencies(candidate, 'owner/repo', fixture.root) { command, cwd ->
            if (command.take(3) != ['gh', 'attestation', 'verify']) {
                return run(command, cwd)
            }
            verifications++
            List response = attestation(dependency.commit)
            response[0].verificationResult.statement.subject = names.take(4).collect {
                [digest: [sha256: CandidateFiles.sha256(new File(fixture.bundle, it))]]
            }
            JsonOutput.toJson(response)
        }
        assertEquals(1, verifications)
        // Patch aliases resolve the same owner files, without per-runtime evidence assets.
        ['26.1-fabric', '26.1.1-fabric'].each { id ->
            candidate.records[id] = candidate.records[fixture.target.id] + [id: id]
        }
        File extra = new File(fixture.bundle, 'other-library.jar')
        extra.text = 'different binary'
        names << extra.name
        candidate.records['other'] = candidate.records[fixture.target.id] + [
                id: 'other', library: CandidateFiles.reference(fixture.bundle, extra.name)]
        commands.clear()
        Map aliases = ReleaseChecks.verifyLibraryDependencies(candidate, 'owner/repo', fixture.root, run)
        assertEquals(aliases['26.1-fabric'].artifact, aliases['26.1.1-fabric'].artifact)
        assertEquals(dependency.commit, aliases['26.1.1-fabric'].source_commit)
        assertEquals(extra.name, aliases.other.artifact.path)
        List downloads = commands.findAll { it.take(3) == ['gh', 'release', 'download'] }
        assertEquals(1, downloads.size())
        assertEquals(1, downloads.first().count(extra.name))
        assertEquals(1, downloads.first().count(fixture.record.library.path))
        assertEquals(5, commands.count { it.take(3) == ['gh', 'attestation', 'verify'] })
        assertEquals(4, commands.count { it.take(2) == ['gh', 'api'] })
        names.remove(extra.name)
        candidate.records.remove('other')
        candidate.records.remove('26.1-fabric')
        candidate.records.remove('26.1.1-fabric')
        draftLibrary = true
        assertThrows(Exception) { ReleaseChecks.verifyLibraryDependencies(candidate, 'owner/repo', fixture.root, run) }
        Map first = candidate.records[fixture.target.id]
        candidate.records['26.1-fabric'] = first + [id: '26.1-fabric',
                library_sources: first.library_sources + [sha256: '0' * 64]]
        assertTrue(assertThrows(GradleException) {
            ReleaseChecks.verifyLibraryDependencies(candidate, 'owner/repo', fixture.root, run, true, true)
        }.message.contains('Changed or invalid candidate file'))
        assertFalse(new File(fixture.bundle, 'cbbg-lib-1.0.0-provenance.jsonl').exists())
        assertFalse(first.containsKey('library_provenance'))

        // A corrected draft may carry a different attestation on the next attempt.
        new File(fixture.bundle, 'provenance.jsonl').text = '{"corrected":true}\n'
        candidate.records['26.1-fabric'].library_sources = first.library_sources
        Map draftReport = ReleaseChecks.verifyLibraryDependencies(candidate, 'owner/repo', fixture.root, run, true, true)
        Map bound = candidate.records[fixture.target.id]
        assertEquals(bound.library_provenance, candidate.records['26.1-fabric'].library_provenance)
        candidate.records.remove('26.1-fabric')
        assertEquals(CandidateFiles.sha256(new File(fixture.bundle, bound.library_provenance.path)),
                draftReport[fixture.target.id].provenance_sha256)
        assertEquals(dependency.commit, bound.library_source_commit)
        fixture.file.text = JsonOutput.toJson(candidate.data)
        Map publicFiles = ReleaseChecks.publicFiles(new CandidateManifest(fixture.file))
        assertFalse(publicFiles.containsKey(bound.library_provenance.path))
        assertFalse(publicFiles.containsKey(bound.library.path))
        assertFalse(publicFiles.containsKey(bound.utilities.path))
        draftFallback = true
        ['lib/v1.0.0', 'lib/v1.0.0+mc26.3-fabric'].each { tag ->
            dependency.release = tag
            bound.library_release = tag
            assertEquals(tag, ReleaseChecks.verifyLibraryDependencies(candidate, 'owner/repo', fixture.root, run, true)[fixture.target.id].release)
        }
        dependency.release = 'lib/v1.0.0'
        bound.library_release = dependency.release
        draftFallback = false
        draftLibrary = false
        Map originalUtilities = bound.utilities
        bound.utilities = originalUtilities + [sha256: '0' * 64]
        assertThrows(Exception) { ReleaseChecks.verifyLibraryDependencies(candidate, 'owner/repo', fixture.root, run) }
        bound.utilities = originalUtilities
        Map originalUtilitySources = bound.utilities_sources
        bound.remove('utilities_sources')
        assertTrue(assertThrows(GradleException) {
            ReleaseChecks.verifyLibraryDependencies(candidate, 'owner/repo', fixture.root, run)
        }.message.contains('binary/source references'))
        bound.utilities_sources = originalUtilitySources
        wrongDigest = true
        assertTrue(assertThrows(GradleException) {
            ReleaseChecks.verifyLibraryDependencies(candidate, 'owner/repo', fixture.root, run)
        }.message.contains('asset digest differs'))
        wrongDigest = false
        changedTag = true
        tagCalls = 0
        assertTrue(assertThrows(GradleException) {
            ReleaseChecks.verifyLibraryDependencies(candidate, 'owner/repo', fixture.root, run)
        }.message.contains('changed during dependency verification'))
        changedTag = false
        wrongSubject = true
        assertTrue(assertThrows(GradleException) {
            ReleaseChecks.verifyLibraryDependencies(candidate, 'owner/repo', fixture.root, run)
        }.message.contains('verified immutable library provenance'))
    }

    @Test void mainFinalizationRejectsDraftLibraryDependencies() {
        Map fixture = CandidateFixture.create(directory)
        CandidateFixture.utilities(fixture)
        fixture.record.library = fixture.record.utilities
        fixture.record.library_sources = fixture.record.utilities_sources
        fixture.file.text = JsonOutput.toJson(fixture.manifest)
        CandidateManifest candidate = new CandidateManifest(fixture.file)
        assertTrue(assertThrows(GradleException) {
            ReleaseChecks.verifyLibraryDependencies(candidate, 'owner/repo', fixture.root) { command, cwd ->
                throw new AssertionError('Missing library release must fail before remote calls')
            }
        }.message.contains('requires library_release'))
        fixture.record.library_release = 'lib/v1.0.0'
        fixture.file.text = JsonOutput.toJson(fixture.manifest)
        candidate = new CandidateManifest(fixture.file)
        assertTrue(assertThrows(Exception) {
            ReleaseChecks.verifyLibraryDependencies(candidate, 'owner/repo', fixture.root) { command, cwd ->
                JsonOutput.toJson([tag_name: 'lib/v1.0.0', draft: true, prerelease: false,
                                  immutable: false, body: 'notes', assets: []])
            }
        }.message.contains('immutable published release'))
    }

    @Test
    void provenanceUsesPinnedAttestationFlagsAndRejectsWrongSubject() {
        Map fixture = CandidateFixture.create(directory)
        List<List<String>> commands = []
        Closure run = runFor(fixture, commands)
        Map report = ReleaseChecks.provenance(fixture.file,
                new File(fixture.bundle, 'provenance.jsonl'), 'owner/repo', run)
        assertEquals(4, report.subjects.size())
        assertTrue(report.subjects.any { it.sha256 == fixture.record.mapping.sha256 })
        assertFalse(report.releaseAcceptance)
        List<String> flags = commands.find { it.take(3) == ['gh', 'attestation', 'verify'] }
        assertEquals(fixture.manifest.commit, flags[flags.indexOf('--signer-digest') + 1])
        assertEquals('refs/tags/v1.4.0', flags[flags.indexOf('--source-ref') + 1])
        assertTrue(flags.contains('--deny-self-hosted-runners'))
        Closure bad = { List<String> command, File cwd ->
            if (command.take(3) == ['gh', 'attestation', 'verify']) {
                return JsonOutput.toJson(attestation('0' * 64))
            }
            run(command, cwd)
        }
        assertThrows(IllegalArgumentException) {
            ReleaseChecks.provenance(fixture.file,
                    new File(fixture.bundle, 'provenance.jsonl'), 'owner/repo', bad)
        }
    }

    @Test
    void sharedStatementCoversOnlyItsVerifiedDigestsWithinOneCheck() {
        Map fixture = CandidateFixture.create(directory)
        File bundle = new File(fixture.bundle, 'provenance.jsonl')
        List hashes = [CandidateFiles.sha256(fixture.file), fixture.record.artifact.sha256,
                       fixture.record.sources.sha256, fixture.record.mapping.sha256]
        List calls = []
        Closure run = { List command, File cwd ->
            String hash = CandidateFiles.sha256(new File(command[3]))
            calls << hash
            List response = attestation(hash)
            if (hash == hashes.first()) {
                response[0].verificationResult.statement.subject = hashes.collect { [digest: [sha256: it]] }
            }
            JsonOutput.toJson(response)
        }
        Map report = ReleaseChecks.provenance(fixture.file, bundle, 'owner/repo', run)
        assertEquals(hashes, report.subjects*.sha256)
        assertEquals([hashes.first()], calls)

        calls.clear()
        String mapping = hashes.removeLast()
        ReleaseChecks.provenance(fixture.file, bundle, 'owner/repo', run)
        assertEquals([hashes.first(), mapping], calls)
    }

    @Test
    void provenanceRejectsChangesDuringAttestationVerification() {
        Map fixture = CandidateFixture.create(directory)
        File bundle = new File(fixture.bundle, 'provenance.jsonl')
        Closure fake = runFor(fixture, [])
        Closure changing = { List<String> command, File cwd ->
            if (command.take(3) == ['gh', 'attestation', 'verify']) {
                bundle.append('changed\n')
            }
            fake(command, cwd)
        }
        assertTrue(assertThrows(IllegalArgumentException) {
            ReleaseChecks.provenance(fixture.file, bundle, 'owner/repo', changing)
        }.message.contains('changed'))
    }

    @Test
    void modReleaseKeepsLibraryProvenanceInThePrivateCandidate() {
        Map fixture = CandidateFixture.create(directory, true, true)
        fixture.manifest.product = 'cbbg'
        fixture.manifest.release = 'v1.5.1'
        fixture.record.library_source_commit = 'b' * 40
        fixture.record.library_release = 'lib/v1.1.0'
        [library: 'library.jar', library_sources: 'library-sources.jar',
         library_provenance: 'cbbg-lib-1.1.0-provenance.jsonl'].each { kind, name ->
            new File(fixture.bundle, name).text = name
            fixture.record[kind] = CandidateFiles.reference(fixture.bundle, name)
        }
        fixture.file.text = JsonOutput.toJson(fixture.manifest)
        CandidateFixture.checksums(fixture.bundle)
        CandidateManifest candidate = new CandidateManifest(fixture.file)
        ReleaseEvidence.assemble(candidate, fixture.target.id)
        Map dependency = fixture.record.library_provenance
        assertEquals(dependency.sha256, candidate.releaseFiles()[dependency.path])

        File output = new File(directory, 'public-assets')
        Map assets = ReleaseChecks.preparePublicAssets(fixture.file, output)
        assertEquals([fixture.record.artifact.path, fixture.record.sources.path, 'provenance.jsonl', 'SHA256SUMS'] as Set,
                assets.keySet())
        assertFalse(new File(output, 'SHA256SUMS').text.contains(dependency.path))
    }

    @Test
    void explicitProductsPublishTheirOwnArtifacts() {
        Map fixture = CandidateFixture.create(directory)
        CandidateFixture.utilities(fixture)
        fixture.manifest.product = 'cbbg'
        fixture.file.text = JsonOutput.toJson(fixture.manifest)
        Map mainFiles = ReleaseChecks.publicFiles(new CandidateManifest(fixture.file))
        assertFalse(mainFiles.containsKey(fixture.record.utilities.path))
        assertFalse(mainFiles.containsKey(fixture.record.utilities_sources.path))

        fixture.manifest.product = 'lib'
        fixture.manifest.release = 'lib/v1.0.0'
        File contract = new File(fixture.bundle, fixture.record.client_tests.contract.path)
        Map scenarios = CandidateFiles.read(contract) as Map
        scenarios.product = 'lib'
        contract.text = JsonOutput.toJson(scenarios)
        fixture.record.client_tests.contract.sha256 = CandidateFiles.sha256(contract)
        fixture.file.text = JsonOutput.toJson(fixture.manifest)
        Map libraryFiles = ReleaseChecks.publicFiles(new CandidateManifest(fixture.file))
        assertEquals(fixture.record.utilities.sha256, libraryFiles[fixture.record.utilities.path])
        assertEquals(fixture.record.utilities_sources.sha256, libraryFiles[fixture.record.utilities_sources.path])
    }

    @Test
    void utilitiesAreAttestedAndCopiedOnceIntoPublicAssetsAndChecksums() {
        Map fixture = SharedPublicationFixture.multiple(directory)
        CandidateFixture.utilities(fixture)
        List<List<String>> commands = []
        Map report = ReleaseChecks.provenance(fixture.file,
                new File(fixture.bundle, 'provenance.jsonl'), 'owner/repo', runFor(fixture, commands))
        ['utilities', 'utilities_sources'].each { kind ->
            assertEquals(1, report.subjects.count { it.sha256 == fixture.record[kind].sha256 })
        }
        Map files = ReleaseChecks.publicFiles(new CandidateManifest(fixture.file))
        File assets = new File(directory, 'public-utilities')
        assertEquals(files, ReleaseChecks.preparePublicAssets(fixture.file, assets))
        ['utilities', 'utilities_sources'].each { kind ->
            Map reference = fixture.record[kind]
            assertEquals(reference.sha256, files[reference.path])
            assertEquals(reference.sha256, CandidateFiles.sha256(new File(assets, reference.path)))
            assertTrue(new File(assets, 'SHA256SUMS').readLines().contains(reference.sha256 + '  ' + reference.path))
        }
        assertEquals(files.SHA256SUMS, CandidateFiles.sha256(new File(assets, 'SHA256SUMS')))
        String output = ReleaseChecks.githubValues(Publication.metadata(fixture.file, fixture.root, 'Release notes').records[0],
                fixture.target, new File(fixture.bundle, fixture.record.artifact.path),
                new File(fixture.bundle, fixture.record.sources.path))
        ['utilities', 'utilities_sources'].each { kind ->
            assertTrue(output.readLines().contains(kind + '=' + new File(fixture.bundle, fixture.record[kind].path).absolutePath))
        }
    }

    @Test
    void verifyRetainsRuntimeReportAndRequiresExactResultIndexes() {
        Map fixture = CandidateFixture.create(directory)
        List<List<String>> commands = []
        Closure run = runFor(fixture, commands)
        File index = new File(directory, 'result-index.json')
        index.text = '{}'
        Map report = ReleaseChecks.verify(fixture.file, [(fixture.target.id): index],
                new File(fixture.bundle, 'provenance.jsonl'), fixture.root, 'owner/repo', run)
        assertEquals('preserved', report.targets[fixture.target.id].runtime.runs[0].raw)
        assertFalse(report.releaseAcceptance)
        String missing = assertThrows(IllegalArgumentException) {
            ReleaseChecks.verify(fixture.file, [:], new File(fixture.bundle, 'provenance.jsonl'),
                    fixture.root, 'owner/repo', run)
        }.message
        assertTrue(missing.contains(fixture.target.id), missing)
        assertTrue(missing.contains('-Presults.<target-id>=<index.json>'), missing)
        Closure wrongTarget = { List<String> command, File cwd ->
            if (command[0] == 'python3') {
                return JsonOutput.toJson([target: 'wrong', manifest_sha256: CandidateFiles.sha256(fixture.file),
                        source_commit: fixture.manifest.commit, release: fixture.manifest.release])
            }
            run(command, cwd)
        }
        assertThrows(IllegalArgumentException) {
            ReleaseChecks.verify(fixture.file, [(fixture.target.id): index],
                    new File(fixture.bundle, 'provenance.jsonl'), fixture.root, 'owner/repo', wrongTarget)
        }
    }

    @Test
    void routesOnlyNativeNeoForgeModsToTheModernForgeRunner() {
        Map target = [loader: 'neoforge', buildProfile: 'neoforge-modern', renderer: 'blaze-gpu-format']
        assertTrue(ReleaseChecks.usesModernForgeRunner(target, 'cbbg'))
        assertFalse(ReleaseChecks.usesModernForgeRunner(target, 'lib'))
        assertFalse(ReleaseChecks.usesModernForgeRunner(target + [renderer: 'renderpearl'], 'cbbg'))
    }

    @Test
    void requiresTheExactNeoForgeRuntimeMatrixAndItsCandidateIdentities() {
        File root = new File(directory, 'neoforge-source')
        File contract = new File(root, 'runtime-locks/26.3-neoforge-scenarios.json')
        contract.parentFile.mkdirs()
        contract.text = JsonOutput.toJson([profiles: [none: [backends: ['opengl', 'vulkan']]]])
        File runner = new File(root, 'scripts/neoforge_smoke.py')
        runner.parentFile.mkdirs()
        runner.text = '# synthetic runner identity\n'
        String contractHash = CandidateFiles.sha256(contract)
        Map record = [id: '26.3-neoforge', artifact: [sha256: 'a' * 64], client_tests: [
                contract: [sha256: contractHash], drivers: [ordinary: [sha256: 'b' * 64]],
                dependency_lock: [sha256: 'c' * 64], runtime_lock: [sha256: 'd' * 64]]]
        Map report = [smokeComplete: true, releaseAcceptance: false, candidate_sha256: 'a' * 64,
                      driver_sha256: 'b' * 64, dependency_lock_sha256: 'c' * 64, runtime_lock_sha256: 'd' * 64,
                      contract_sha256: contractHash, runner_sha256: CandidateFiles.sha256(runner),
                      runs: [[backend: 'opengl', profile: 'none'], [backend: 'vulkan', profile: 'none']]]
        ReleaseChecks.verifyNeoForgeRuntime(report, record, root)
        Map archived = report + [runner_sha256: 'e' * 64]
        ReleaseChecks.verifyNeoForgeRuntime(archived, record, root, 'cbbg', 'e' * 64)
        assertThrows(IllegalArgumentException) {
            ReleaseChecks.verifyNeoForgeRuntime(archived, record, root, 'cbbg', 'f' * 64)
        }
        List mutations = [[smokeComplete: false], [runs: report.runs.take(1)], [runs: [report.runs[0], report.runs[0]]],
                          [releaseAcceptance: true], [candidate_sha256: 'f' * 64], [runner_sha256: 'f' * 64]]
        mutations.each { mutation ->
            assertThrows(IllegalArgumentException) {
                ReleaseChecks.verifyNeoForgeRuntime(report + mutation, record, root)
            }
        }
        contract.append('\n')
        assertThrows(IllegalArgumentException) { ReleaseChecks.verifyNeoForgeRuntime(report, record, root) }

        File libraryContract = new File(root, 'runtime-locks/lib/26.3-neoforge-scenarios.json')
        libraryContract.parentFile.mkdirs()
        libraryContract.text = contract.text
        File libraryRunner = new File(root, 'scripts/neoforge_library_smoke.py')
        libraryRunner.text = '# standalone library runner identity\n'
        File windowLauncher = new File(root, 'scripts/native_window_smoke.py')
        windowLauncher.text = '# window launcher identity\n'
        String libraryContractHash = CandidateFiles.sha256(libraryContract)
        Map libraryRecord = record + [client_tests: record.client_tests + [contract: [sha256: libraryContractHash]]]
        Map libraryReport = report + [contract_sha256: libraryContractHash,
                                      runner_sha256: CandidateFiles.sha256(libraryRunner),
                                      launcher_sha256: CandidateFiles.sha256(runner),
                                      window_launcher_sha256: CandidateFiles.sha256(windowLauncher)]
        ReleaseChecks.verifyNeoForgeRuntime(libraryReport, libraryRecord, root, 'lib')
        assertThrows(IllegalArgumentException) {
            ReleaseChecks.verifyNeoForgeRuntime(libraryReport + [window_launcher_sha256: 'e' * 64], libraryRecord, root, 'lib')
        }
        assertThrows(IllegalArgumentException) {
            ReleaseChecks.verifyNeoForgeRuntime(libraryReport + [launcher_sha256: 'e' * 64], libraryRecord, root, 'lib')
        }
        assertThrows(IllegalArgumentException) {
            ReleaseChecks.verifyNeoForgeRuntime(libraryReport, libraryRecord, root)
        }
    }

    @Test
    void finalizeChecksDraftAndWritesOnlyLocalUnpublishedReport() {
        Map fixture = CandidateFixture.create(directory)
        File notes = new File(directory, 'notes.md')
        notes.text = 'Release notes'
        File result = new File(directory, 'result-index.json')
        result.text = '{}'
        File output = new File(directory, 'finalization.json')
        List<List<String>> commands = []
        Map report = ReleaseChecks.finalizeCandidate(fixture.file, [(fixture.target.id): result],
                fixture.root, 'owner/repo', fixture.manifest.release, notes, output, false,
                runFor(fixture, commands))
        assertFalse(report.published)
        assertTrue(output.isFile())
        assertFalse(commands.any { it.contains('PATCH') })
        assertThrows(IllegalArgumentException) {
            ReleaseChecks.finalizeCandidate(fixture.file, [(fixture.target.id): result],
                    fixture.root, 'owner/repo', fixture.manifest.release, notes, output, false,
                    runFor(fixture, []))
        }
    }

    @Test
    void finalizeRejectsMovedTagAndChangedDownloadedAssetBeforeReport() {
        Map fixture = CandidateFixture.create(directory)
        File notes = new File(directory, 'notes.md')
        notes.text = 'Release notes'
        File result = new File(directory, 'result-index.json')
        result.text = '{}'
        Closure fake = runFor(fixture, [])
        File wrongTagOutput = new File(directory, 'wrong-tag.json')
        Closure movedTag = { List<String> command, File cwd ->
            if (command.take(2) == ['gh', 'api'] && command[2].contains('/commits/')) {
                return JsonOutput.toJson([sha: 'b' * 40])
            }
            fake(command, cwd)
        }
        assertThrows(IllegalArgumentException) {
            ReleaseChecks.finalizeCandidate(fixture.file, [(fixture.target.id): result],
                    fixture.root, 'owner/repo', fixture.manifest.release, notes,
                    wrongTagOutput, false, movedTag)
        }
        assertFalse(wrongTagOutput.exists())
        File changedOutput = new File(directory, 'changed-download.json')
        Closure changedDownload = { List<String> command, File cwd ->
            String value = fake(command, cwd)
            if (command.take(3) == ['gh', 'release', 'download']) {
                new File(command[command.indexOf('--dir') + 1], 'candidate.json').append('changed')
            }
            value
        }
        assertThrows(IllegalArgumentException) {
            ReleaseChecks.finalizeCandidate(fixture.file, [(fixture.target.id): result],
                    fixture.root, 'owner/repo', fixture.manifest.release, notes,
                    changedOutput, false, changedDownload)
        }
        assertFalse(changedOutput.exists())
    }

    @Test
    void failedPublicationRequestLeavesManualUncertaintyRecord() {
        Map fixture = CandidateFixture.create(directory)
        File notes = new File(directory, 'notes.md')
        notes.text = 'Release notes'
        File result = new File(directory, 'result-index.json')
        result.text = '{}'
        File output = new File(directory, 'uncertain.json')
        Closure fake = runFor(fixture, [])
        Closure failing = { List<String> command, File cwd ->
            if (command.contains('PATCH')) {
                throw new IllegalStateException('simulated failure')
            }
            fake(command, cwd)
        }
        assertTrue(assertThrows(IllegalStateException) {
            ReleaseChecks.finalizeCandidate(fixture.file, [(fixture.target.id): result],
                    fixture.root, 'owner/repo', fixture.manifest.release, notes, output, true, failing)
        }.message.contains('manual inspection'))
        assertTrue(output.isFile())
        assertNull(CandidateFiles.read(output).published)
    }

    @Test
    void libraryPublicationLeavesLatestForTheMod() {
        ['lib/v1.1.0', 'lib/v1.1.1-rc.1', 'lib/v1.1.1+mc26.3-fabric'].each { tag ->
            assertEquals([draft: false, body: 'Release notes', make_latest: 'false'],
                    ReleaseChecks.publicationRequest(ReleaseIdentity.parse(tag), 'Release notes'))
        }
    }

    @Test
    void confirmedPublicationUsesSameDraftAssetsAndRecordsUrl() {
        Map fixture = CandidateFixture.create(directory)
        File notes = new File(directory, 'notes.md')
        notes.text = 'Release notes'
        File result = new File(directory, 'result-index.json')
        result.text = '{}'
        File output = new File(directory, 'published.json')
        List<List<String>> commands = []
        Closure draft = runFor(fixture, commands)
        Closure published = runFor(fixture, commands, true)
        boolean patched = false
        Closure fake = { List<String> command, File cwd ->
            if (command.contains('PATCH')) {
                commands << command
                File request = new File(command[command.indexOf('--input') + 1])
                assertEquals([draft: false, body: notes.text], CandidateFiles.read(request))
                patched = true
                return '{}'
            }
            (patched ? published : draft)(command, cwd)
        }
        Map report = ReleaseChecks.finalizeCandidate(fixture.file, [(fixture.target.id): result],
                fixture.root, 'owner/repo', fixture.manifest.release, notes, output, true, fake)
        assertTrue(patched)
        assertTrue(report.published)
        assertEquals('https://example.invalid/release', report.url)
        assertEquals(true, CandidateFiles.read(output).published)
        assertEquals(1, commands.count { it.contains('PATCH') })
    }

    @Test
    void finalizationFindsDraftWhenReleaseByTagApiReturnsNotFound() {
        Map fixture = CandidateFixture.create(directory)
        File notes = new File(directory, 'notes.md')
        notes.text = 'Release notes'
        File result = new File(directory, 'result-index.json')
        result.text = '{}'
        List<List<String>> commands = []
        Closure normal = runFor(fixture, commands)
        Closure draftApi = { List<String> command, File cwd ->
            if (command.take(2) == ['gh', 'api'] && command[2].contains('/releases/tags/')) {
                throw new GradleException('gh failed: gh: Not Found (HTTP 404)')
            }
            if (command.take(2) == ['gh', 'api'] && command[2].contains('/releases?')) {
                commands << command
                Map selected = CandidateFiles.parse(new StringReader(normal(
                        ['gh', 'api', 'repos/owner/repo/releases/tags/' + fixture.manifest.release], cwd))) as Map
                return JsonOutput.toJson([[tag_name: 'other-release'], selected])
            }
            normal(command, cwd)
        }
        File output = new File(directory, 'draft.json')
        Map report = ReleaseChecks.finalizeCandidate(fixture.file, [(fixture.target.id): result],
                fixture.root, 'owner/repo', fixture.manifest.release, notes, output, false, draftApi)
        assertFalse(report.published)
        assertEquals(2, commands.count { it[0..1] == ['gh', 'api'] && it[2].contains('/releases?') })
    }

    @Test
    void finalizationRejectsChangingDraftAndImmutableSetting() {
        Map fixture = CandidateFixture.create(directory)
        File notes = new File(directory, 'notes.md')
        notes.text = 'Release notes'
        File result = new File(directory, 'result-index.json')
        result.text = '{}'
        Closure normal = runFor(fixture, [])
        int releaseReads = 0
        Closure changed = { List<String> command, File cwd ->
            String response = normal(command, cwd)
            if (command.take(2) == ['gh', 'api'] && command[2].contains('/releases/tags/')) {
                releaseReads++
                if (releaseReads > 1) {
                    Map value = CandidateFiles.parse(new StringReader(response)) as Map
                    value.body = 'Changed notes'
                    return JsonOutput.toJson(value)
                }
            }
            response
        }
        File output = new File(directory, 'changed-draft.json')
        assertThrows(IllegalArgumentException) {
            ReleaseChecks.finalizeCandidate(fixture.file, [(fixture.target.id): result],
                    fixture.root, 'owner/repo', fixture.manifest.release, notes, output, false, changed)
        }
        assertFalse(output.exists())
        Closure setting = { List<String> command, File cwd ->
            if (command.take(2) == ['gh', 'api'] && command[2].endsWith('/immutable-releases')) {
                return JsonOutput.toJson([enabled: false])
            }
            normal(command, cwd)
        }
        assertThrows(IllegalArgumentException) {
            ReleaseChecks.finalizeCandidate(fixture.file, [(fixture.target.id): result],
                    fixture.root, 'owner/repo', fixture.manifest.release, notes, output, false, setting)
        }
        assertFalse(output.exists())
    }

    @Test
    void publicationPreflightChecksImmutableReleaseAndWritesMetadata() {
        Map fixture = CandidateFixture.create(directory)
        File assets = new File(directory, 'download')
        File output = new File(directory, 'publication.json')
        File github = new File(directory, 'github-output.txt')
        List<List<String>> commands = []
        Closure fetch = { String url, Map headers ->
            if (url.endsWith('/tag/game_version')) {
                return [[version: '26.3']]
            }
            if (url.endsWith('/tag/loader')) {
                return [[name: 'fabric']]
            }
            throw new AssertionError('Unexpected lookup: ' + url)
        }
        Map metadata = ReleaseChecks.preparePublication(fixture.manifest.release, 'owner/repo',
                fixture.root, assets, output, github, 'modrinth',
                runFor(fixture, commands, true), fetch)
        assertEquals([fixture.target.id], metadata.records[0].targets)
        assertTrue(output.isFile())
        assertFalse(metadata.containsKey('dry_run_only'))
        Publication.requireUploadAllowed(metadata)
        assertTrue(github.text.contains('target=' + fixture.target.id))
        assertTrue(github.text.readLines().contains('cf_game_versions='))
        assertFalse(commands.any { it.contains('PATCH') })
    }

    @Test
    void privateCandidateSupportsAReleaseWithOnlyPublicFiles() {
        Map fixture = CandidateFixture.create(directory, true, true)
        fixture.manifest.release = 'v1.4.0+mc26.3-fabric'
        fixture.file.text = JsonOutput.toJson(fixture.manifest)
        CandidateFixture.checksums(fixture.bundle)
        CandidateManifest candidate = new CandidateManifest(fixture.file)
        ReleaseEvidence.assemble(candidate, fixture.target.id)
        Map<String, String> publicFiles = ReleaseChecks.publicFiles(candidate)
        assertEquals(4, publicFiles.size())
        assertFalse(publicFiles.containsKey(fixture.record.mapping.path))
        assertFalse(publicFiles.containsKey(fixture.record.sbom.path))
        assertFalse(publicFiles.containsKey('candidate.json'))
        File publicAssets = new File(directory, 'public-assets')
        assertEquals(publicFiles, ReleaseChecks.preparePublicAssets(fixture.file, publicAssets))
        assertEquals(publicFiles.keySet(), publicAssets.listFiles()*.name as Set)
        assertThrows(IllegalArgumentException) {
            ReleaseChecks.preparePublicAssets(fixture.file, publicAssets)
        }
        Map release = [id: 14, tag_name: fixture.manifest.release, draft: false,
                       prerelease: false, immutable: true, name: 'Release',
                       body: 'Release notes\n\n<!-- cbbg-candidate-run: 42 -->\n',
                       assets: publicFiles.collect { name, hash ->
                           [name: name, state: 'uploaded', id: 1, size: 1,
                            digest: 'sha256:' + hash, updated_at: 'now']
                       }]
        List<List<String>> commands = []
        Closure base = runFor(fixture, commands, true)
        Closure run = { List<String> command, File cwd ->
            if (command.take(2) == ['gh', 'api'] && command[2].endsWith('/actions/runs/42')) {
                return JsonOutput.toJson([head_sha: fixture.manifest.commit,
                                          event: 'workflow_dispatch', conclusion: 'success',
                                          path: '.github/workflows/release.yml'])
            }
            if (command.take(2) == ['gh', 'api'] && command[2].contains('/releases/tags/')) {
                return JsonOutput.toJson(release)
            }
            if (command.take(3) == ['gh', 'run', 'download']) {
                commands << command
                File target = new File(command[command.indexOf('--dir') + 1])
                fixture.bundle.listFiles().each { new File(target, it.name).bytes = it.bytes }
                return ''
            }
            if (command.take(3) == ['gh', 'release', 'download']) {
                commands << command
                File target = new File(command[command.indexOf('--dir') + 1])
                publicFiles.keySet().findAll { it != 'SHA256SUMS' }.each { name ->
                    new File(target, name).bytes = new File(fixture.bundle, name).bytes
                }
                new File(target, 'SHA256SUMS').text = publicFiles.keySet().findAll { it != 'SHA256SUMS' }
                        .sort().collect { publicFiles[it] + '  ' + it }.join('\n') + '\n'
                return ''
            }
            base(command, cwd)
        }
        File assets = new File(directory, 'download')
        Map metadata = ReleaseChecks.preparePublication(fixture.manifest.release, 'owner/repo',
                fixture.root, assets, new File(directory, 'publication.json'),
                new File(directory, 'github-output.txt'), 'modrinth', run, modrinthLabels())
        assertEquals([fixture.target.id], metadata.records[0].targets)
        assertTrue(commands.any { it.take(3) == ['gh', 'run', 'download'] })
        assertFalse(assets.listFiles().toList().size() == publicFiles.size())
        assertEquals(1, commands.count { it.take(3) == ['gh', 'release', 'download'] })
        Closure recheck = { String label ->
            commands.clear()
            ReleaseChecks.preparePublication(fixture.manifest.release, 'owner/repo', fixture.root,
                    new File(directory, label), new File(directory, label + '.json'),
                    new File(directory, label + '.txt'), 'modrinth', run, modrinthLabels(), false,
                    [target: fixture.target.id, digest: CandidateFiles.sha256(new File(directory, 'publication.json'))])
            assertEquals(1, commands.count { it.take(3) == ['gh', 'run', 'download'] })
            assertTrue(commands.any { it.take(3) == ['gh', 'attestation', 'verify'] })
            commands.count { it.take(3) == ['gh', 'release', 'download'] }
        }
        Map draft = release + [draft: true, immutable: false]
        Closure prepareDraft = { String label, boolean dryRun, Map snapshot ->
            commands.clear()
            ReleaseChecks.preparePublication(fixture.manifest.release, 'owner/repo', fixture.root,
                    new File(directory, label), new File(directory, label + '.json'),
                    new File(directory, label + '.txt'), 'modrinth', run, modrinthLabels(),
                    dryRun, [:], snapshot)
        }
        assertTrue(prepareDraft('dry-snapshot', true, draft).dry_run_only)
        assertFalse(commands.any { it.take(3) == ['gh', 'release', 'download'] })
        assertTrue(commands.any { it.take(3) == ['gh', 'run', 'download'] })
        assertTrue(commands.any { it.take(3) == ['gh', 'attestation', 'verify'] })
        assertThrows(IllegalArgumentException) { prepareDraft('real', false, draft) }
        assertThrows(IllegalArgumentException) { prepareDraft('wrong-channel', true, release) }
        assertThrows(IllegalArgumentException) { prepareDraft('no-run', true, draft + [body: 'No candidate']) }
        for (String invalid : [null, 'sha256:' + '0' * 64]) {
            Map damaged = draft + [assets: [draft.assets[0] + [digest: invalid]] + draft.assets.tail()]
            assertThrows(IllegalArgumentException) { prepareDraft('bad-hash-' + (invalid == null), true, damaged) }
        }
        assertEquals(0, recheck('all-digests'))
        def digest = release.assets[0].digest
        release.assets[0].digest = null
        assertEquals(1, recheck('missing-digest'))
        release.assets[0].digest = 'sha256:' + '0' * 64
        assertThrows(IllegalArgumentException) { recheck('mismatched-digest') }
        release.assets[0].digest = digest
        Map selected = ReleaseChecks.selectPublication(fixture.manifest.release, 'owner/repo',
                fixture.root, assets, new File(directory, 'publication.json'), fixture.target.id,
                new File(directory, 'selected.txt'), run, modrinthLabels(), 'modrinth')
        assertEquals([fixture.target.id], selected.targets)
        release.draft = true
        release.immutable = false
        File notes = new File(directory, 'notes.md')
        notes.text = 'Release notes\n'
        File result = new File(directory, 'results.json')
        result.text = '{}'
        Map finalization = ReleaseChecks.finalizeCandidate(fixture.file, [(fixture.target.id): result],
                fixture.root, 'owner/repo', fixture.manifest.release, notes,
                new File(directory, 'finalization.json'), false, run)
        assertEquals(publicFiles, finalization.files)
        assertTrue(finalization.notes.contains('<!-- cbbg-candidate-run: 42 -->'))
        release.draft = false
        release.immutable = true
        Closure wrongRun = { List<String> command, File cwd ->
            if (command.take(2) == ['gh', 'api'] && command[2].endsWith('/actions/runs/42')) {
                return JsonOutput.toJson([head_sha: '0' * 40, event: 'workflow_dispatch',
                                          conclusion: 'success', path: '.github/workflows/release.yml'])
            }
            run(command, cwd)
        }
        assertThrows(IllegalArgumentException) {
            ReleaseChecks.preparePublication(fixture.manifest.release, 'owner/repo', fixture.root,
                    new File(directory, 'wrong-run-download'), new File(directory, 'wrong-run.json'),
                    new File(directory, 'wrong-run-output.txt'), 'modrinth', wrongRun, modrinthLabels())
        }
        Map wrongAsset = release.assets[0].clone() as Map
        release.assets[0] = wrongAsset + [digest: 'sha256:' + ('0' * 64)]
        assertThrows(IllegalArgumentException) {
            ReleaseChecks.preparePublication(fixture.manifest.release, 'owner/repo', fixture.root,
                    new File(directory, 'wrong-public-download'), new File(directory, 'wrong-public.json'),
                    new File(directory, 'wrong-public-output.txt'), 'modrinth', run, modrinthLabels())
        }
    }

    private static Closure modrinthLabels() {
        { String url, Map headers ->
            if (url.endsWith('/tag/game_version')) {
                return [[version: '26.3']]
            }
            if (url.endsWith('/tag/loader')) {
                return [[name: 'fabric']]
            }
            throw new AssertionError('Unexpected lookup: ' + url)
        }
    }

    @Test
    void sharedReleasePreflightChecksAllRecordsAndSelectionRevalidatesRelease() {
        Map fixture = SharedPublicationFixture.multiple(directory)
        Closure fetch = { String url, Map headers ->
            if (url.endsWith('/tag/game_version')) {
                return [[version: '26.3'], [version: '26.2']]
            }
            if (url.endsWith('/tag/loader')) {
                return [[name: 'fabric']]
            }
            throw new AssertionError('Unexpected lookup: ' + url)
        }
        File assets = new File(directory, 'download')
        File metadataFile = new File(directory, 'publication.json')
        File github = new File(directory, 'github.txt')
        Closure run = runFor(fixture, [], true)
        Map metadata = ReleaseChecks.preparePublication(fixture.manifest.release, 'owner/repo',
                fixture.root, assets, metadataFile, github, 'modrinth', run, fetch)
        assertEquals(2, metadata.records.size())
        assertTrue(github.text.contains('matrix={"target":["26.3-fabric","26.2-fabric"]}'))
        assertFalse(github.text.readLines().any { it.startsWith('artifact=') })
        String digest = CandidateFiles.sha256(metadataFile)
        assertTrue(github.text.readLines().contains('digest=' + digest))
        Closure recheck = { String label, String target, String expected ->
            File values = new File(directory, label + '.txt')
            ReleaseChecks.preparePublication(fixture.manifest.release, 'owner/repo',
                    fixture.root, new File(directory, label), new File(directory, label + '.json'),
                    values, 'modrinth', run, fetch, false, [target: target, digest: expected])
            values.text
        }
        String values = recheck('second-owner-recheck', '26.2-fabric', digest)
        assertTrue(values.readLines().contains('target=26.2-fabric'))
        assertFalse(values.readLines().contains('target=26.3-fabric'))
        assertThrows(IllegalArgumentException) { recheck('stale', '26.2-fabric', '0' * 64) }
        assertThrows(IllegalArgumentException) { recheck('absent', 'unknown', digest) }
        assertFalse(new File(directory, 'stale.txt').exists())
        assertFalse(new File(directory, 'absent.txt').exists())
        File selectedOutput = new File(directory, 'selected.txt')
        Map selected = ReleaseChecks.selectPublication(fixture.manifest.release, 'owner/repo',
                fixture.root, assets, metadataFile, '26.2-fabric', selectedOutput, run, fetch, 'modrinth')
        assertEquals(['26.2-fabric'], selected.targets)
        assertTrue(selectedOutput.text.contains('target=26.2-fabric'))
        metadata.records[0].modrinth.changelog = 'Changed unrelated record'
        metadataFile.text = JsonOutput.toJson(metadata)
        File invalidOutput = new File(directory, 'invalid-selected.txt')
        assertThrows(IllegalArgumentException) {
            ReleaseChecks.selectPublication(fixture.manifest.release, 'owner/repo', fixture.root,
                    assets, metadataFile, '26.2-fabric', invalidOutput, run, fetch, 'modrinth')
        }
        assertFalse(invalidOutput.exists())
    }

    @Test
    void selectingDraftRetainsDryRunOnlyAndRejectsSourceAndFileChanges() {
        Map fixture = CandidateFixture.create(directory)
        File assets = new File(directory, 'download')
        File metadataFile = new File(directory, 'publication.json')
        Closure run = runFor(fixture, [])
        ReleaseChecks.preparePublication(fixture.manifest.release, 'owner/repo', fixture.root,
                assets, metadataFile, new File(directory, 'github.txt'), 'modrinth', run,
                modrinthLabels(), true)
        ReleaseChecks.selectPublication(fixture.manifest.release, 'owner/repo', fixture.root,
                assets, metadataFile, fixture.target.id, new File(directory, 'selected.txt'),
                run, modrinthLabels(), 'modrinth')
        assertTrue(CandidateFiles.read(metadataFile).dry_run_only)
        Closure changedSource = { List<String> command, File cwd ->
            command.take(3) == ['git', 'rev-parse', 'HEAD'] ? 'b' * 40 : run(command, cwd)
        }
        assertThrows(IllegalArgumentException) {
            ReleaseChecks.selectPublication(fixture.manifest.release, 'owner/repo', fixture.root,
                    assets, metadataFile, fixture.target.id, new File(directory, 'invalid-source.txt'),
                    changedSource, modrinthLabels(), 'modrinth')
        }
        new File(assets, fixture.record.artifact.path).append('changed')
        assertThrows(Exception) {
            ReleaseChecks.selectPublication(fixture.manifest.release, 'owner/repo', fixture.root,
                    assets, metadataFile, fixture.target.id, new File(directory, 'invalid-file.txt'),
                    run, modrinthLabels(), 'modrinth')
        }
        assertFalse(new File(directory, 'invalid-source.txt').exists())
        assertFalse(new File(directory, 'invalid-file.txt').exists())
    }

    @Test
    void draftDryRunPreflightRetainsPackageAndProvenanceChecksWithoutWrites() {
        Map fixture = CandidateFixture.create(directory)
        List<List<String>> commands = []
        File output = new File(directory, 'publication.json')
        Map metadata = ReleaseChecks.preparePublication(fixture.manifest.release, 'owner/repo',
                fixture.root, new File(directory, 'download'), output,
                new File(directory, 'github.txt'), 'modrinth', runFor(fixture, commands),
                modrinthLabels(), true)
        assertEquals(true, metadata.dry_run_only)
        assertEquals(true, CandidateFiles.read(output).dry_run_only)
        assertEquals([fixture.target.id], metadata.records[0].targets)
        assertTrue(commands.any { it.take(3) == ['gh', 'attestation', 'verify'] })
        assertFalse(commands.any { it.contains('PATCH') || it.contains('--method') })
        assertThrows(org.gradle.api.GradleException) { Publication.requireUploadAllowed(metadata) }
    }

    @Test
    void draftDryRunRejectsChangedIdentityAssetsAndMissingAssets() {
        Map fixture = CandidateFixture.create(directory)
        int attempt = 0
        for (String field : ['id', 'body', 'name', 'digest', 'updated_at', 'missing']) {
            int reads = 0
            Closure normal = runFor(fixture, [])
            Closure changed = { List<String> command, File cwd ->
                String response = normal(command, cwd)
                if (command.take(2) == ['gh', 'api'] && command[2].contains('/releases/tags/')) {
                    reads++
                    Map release = CandidateFiles.parse(new StringReader(response)) as Map
                    if (field == 'missing') {
                        release.assets.remove(0)
                    }
                    else if (reads > 1) {
                        if (field in ['digest', 'updated_at']) {
                            release.assets[0][field] = 'changed'
                        }
                        else {
                            release[field] = field == 'id' ? 99 : 'Changed'
                        }
                    }
                    return JsonOutput.toJson(release)
                }
                response
            }
            File output = new File(directory, 'changed-' + attempt + '.json')
            File github = new File(directory, 'github-' + attempt + '.txt')
            assertThrows(IllegalArgumentException) {
                ReleaseChecks.preparePublication(fixture.manifest.release, 'owner/repo', fixture.root,
                        new File(directory, 'download-' + attempt), output, github, 'modrinth',
                        changed, modrinthLabels(), true)
            }
            assertFalse(output.exists())
            assertFalse(github.exists())
            attempt++
        }
    }

    @Test
    void draftDryRunRejectsInvalidProvenanceAndMissingDownloadedAssets() {
        Map fixture = CandidateFixture.create(directory)
        Closure normal = runFor(fixture, [])
        int attempt = 0
        for (String failure : ['provenance', 'missing']) {
            Closure invalid = { List<String> command, File cwd ->
                if (failure == 'provenance' && command.take(3) == ['gh', 'attestation', 'verify']) {
                    return JsonOutput.toJson(attestation('0' * 64))
                }
                String response = normal(command, cwd)
                if (failure == 'missing' && command.take(3) == ['gh', 'release', 'download']) {
                    new File(command[command.indexOf('--dir') + 1], 'provenance.jsonl').delete()
                }
                response
            }
            File output = new File(directory, 'invalid-' + attempt + '.json')
            assertThrows(failure == 'missing' ? FileNotFoundException : IllegalArgumentException) {
                ReleaseChecks.preparePublication(fixture.manifest.release, 'owner/repo', fixture.root,
                        new File(directory, 'invalid-download-' + attempt), output,
                        new File(directory, 'github.txt'), 'modrinth', invalid, modrinthLabels(), true)
            }
            assertFalse(output.exists())
            attempt++
        }
    }

    @Test
    void curseforgeUploadOutputUsesResolvedVersionIds() {
        Map fixture = CandidateFixture.create(directory)
        Map metadata = Publication.metadata(fixture.file, fixture.root, 'Release notes')
        Closure fetch = { String url, Map headers ->
            if (url.endsWith('/versions')) {
                return [[id: 101, name: '26.3', gameVersionTypeID: 10],
                        [id: 202, name: 'Java 25', gameVersionTypeID: 11],
                        [id: 303, name: 'Fabric', gameVersionTypeID: 12],
                        [id: 404, name: 'Client', gameVersionTypeID: 13]]
            }
            if (url.endsWith('/version-types')) {
                return [[id: 10, name: 'Minecraft 26.3'], [id: 13, name: 'Environment']]
            }
            throw new AssertionError('Unexpected lookup: ' + url)
        }
        Map resolved = Publication.resolve(metadata, 'curseforge', fetch, 'fixture')
        String output = ReleaseChecks.githubValues(resolved.records[0], fixture.target,
                new File(fixture.root, fixture.record.artifact.path),
                new File(fixture.root, fixture.record.sources.path))
        assertTrue(output.readLines().contains('cf_game_versions=101,202,303,404'))
        assertTrue(output.readLines().contains('sources=' + new File(fixture.root, fixture.record.sources.path).absolutePath))
    }

    @Test
    void publicationPreflightRejectsDraftBeforeDownloading() {
        Map fixture = CandidateFixture.create(directory)
        File assets = new File(directory, 'download')
        assertThrows(IllegalArgumentException) {
            ReleaseChecks.preparePublication(fixture.manifest.release, 'owner/repo', fixture.root,
                    assets, new File(directory, 'publication.json'),
                    new File(directory, 'github-output.txt'), 'modrinth', runFor(fixture, []))
        }
        assertFalse(assets.exists())
    }

    @Test
    void publicationPreflightRejectsFailedProvenanceAndChangingAssets() {
        Map fixture = CandidateFixture.create(directory)
        File output = new File(directory, 'publication.json')
        File github = new File(directory, 'github-output.txt')
        Closure normal = runFor(fixture, [], true)
        Closure invalidProvenance = { List<String> command, File cwd ->
            if (command.take(3) == ['gh', 'attestation', 'verify']) {
                return JsonOutput.toJson(attestation('0' * 64))
            }
            normal(command, cwd)
        }
        assertThrows(IllegalArgumentException) {
            ReleaseChecks.preparePublication(fixture.manifest.release, 'owner/repo', fixture.root,
                    new File(directory, 'bad-provenance'), output, github, 'modrinth',
                    invalidProvenance, null)
        }
        assertFalse(output.exists())
        Closure fetch = { String url, Map headers ->
            File artifact = new File(directory, 'changed-assets/' + fixture.record.artifact.path)
            if (artifact.isFile()) {
                artifact.append('changed')
            }
            if (url.endsWith('/tag/game_version')) {
                return [[version: '26.3']]
            }
            if (url.endsWith('/tag/loader')) {
                return [[name: 'fabric']]
            }
            throw new AssertionError('Unexpected lookup: ' + url)
        }
        assertThrows(IllegalArgumentException) {
            ReleaseChecks.preparePublication(fixture.manifest.release, 'owner/repo', fixture.root,
                    new File(directory, 'changed-assets'), output, github, 'modrinth',
                    normal, fetch)
        }
        assertFalse(output.exists())
        assertFalse(github.exists())
    }

    private Map legacyFixture(String version = '1.4.0') {
        Map fixture = CandidateFixture.create(directory)
        fixture.root.toPath().resolve('gradle.properties').toFile().text =
                "mod_version=${version}\narchives_base_name=cbbg\nminecraft_version=26.3\n" +
                "modrinth_project_id=UBlXUQbC\ncurseforge_project_id=1408371\n"
        Map sourceMetadata = [id: 'cbbg', depends: [java: '>=25', fabricloader: '>=0.19.5',
                minecraft: '~26.3', 'fabric-api': '*']]
        File sourceFile = new File(fixture.root, 'src/main/resources/fabric.mod.json')
        sourceFile.parentFile.mkdirs()
        sourceFile.text = JsonOutput.toJson(sourceMetadata)
        File originals = new File(directory, 'old-release-assets')
        originals.mkdirs()
        String base = 'cbbg-' + version + '+mc26.3'
        Map packaged = sourceMetadata + [version: version + '+mc26.3', environment: 'client']
        CandidateFixture.archive(new File(originals, base + '.jar'),
                ['fabric.mod.json': JsonOutput.toJson(packaged).getBytes('UTF-8'),
                 'example/Client.class': [0xca, 0xfe, 0xba, 0xbe, 0, 0, 0, 69] as byte[]])
        CandidateFixture.archive(new File(originals, base + '-sources.jar'),
                ['example/Client.java': 'class Client {}'.getBytes('UTF-8')])
        new File(originals, 'SHA256SUMS').text = 'historical checksum list\n'
        new File(originals, 'release-notes.txt').text = 'Other historical asset\n'
        [root: fixture.root, originals: originals, tag: 'v' + version + '+mc26.3',
         commit: fixture.manifest.commit, prerelease: version.contains('-')]
    }

    private static Closure legacyRun(Map fixture, List<List<String>> commands,
                                     boolean wrongDigest = false) {
        Map release = [id: 4_294_967_297L, tag_name: fixture.tag, draft: false,
                       prerelease: fixture.prerelease, immutable: true, body: 'Old release notes',
                       assets: fixture.originals.listFiles().collect { file ->
                           [name: file.name, state: 'uploaded',
                            digest: 'sha256:' + (wrongDigest ? '0' * 64 : CandidateFiles.sha256(file))]
                       }]
        return { List<String> command, File cwd ->
            commands << command
            if (command.take(3) == ['git', 'rev-parse', 'HEAD'] ||
                    command.take(3) == ['git', 'rev-parse', '--verify']) {
                return fixture.commit + '\n'
            }
            if (command.take(2) == ['git', 'status']) {
                return ''
            }
            if (command.take(2) == ['gh', 'api']) {
                if (command[2].contains('/commits/')) {
                    return JsonOutput.toJson([sha: fixture.commit])
                }
                if (command[2].contains('/releases/tags/')) {
                    return JsonOutput.toJson(release)
                }
            }
            if (command.take(3) == ['gh', 'release', 'download']) {
                File destination = new File(command[command.indexOf('--dir') + 1])
                fixture.originals.listFiles().findAll { it.name in command }.each { file ->
                    new File(destination, file.name).bytes = file.bytes
                }
                return ''
            }
            throw new AssertionError('Unexpected command: ' + command)
        }
    }

    @Test
    void legacyPreflightDownloadsOnlyJarsAndRetainsHistoricalPrereleaseSyntax() {
        Map fixture = legacyFixture('1.4.0-beta')
        List<List<String>> commands = []
        Closure fetch = { String url, Map headers ->
            if (url.endsWith('/tag/game_version')) {
                return [[version: '26.3']]
            }
            if (url.endsWith('/tag/loader')) {
                return [[name: 'fabric']]
            }
            throw new AssertionError('Unexpected lookup: ' + url)
        }
        File assets = new File(directory, 'legacy-download')
        File output = new File(directory, 'legacy-publication.json')
        File github = new File(directory, 'legacy-github.txt')
        Map metadata = ReleaseChecks.prepareLegacyPublication(fixture.tag, 'owner/repo',
                fixture.root, assets, output, github, 'modrinth',
                legacyRun(fixture, commands), fetch)
        assertTrue(metadata.legacy)
        assertEquals([fixture.tag], [metadata.release])
        assertEquals(['26.3-fabric'], metadata.records[0].targets)
        assertTrue(output.isFile())
        assertTrue(github.text.contains('target=26.3-fabric'))
        assertEquals(2, assets.listFiles().length)
        assertTrue(assets.listFiles().every { it.name.endsWith('.jar') })
        assertFalse(commands.any { it.contains('PATCH') })
        ReleaseChecks.selectPublication(fixture.tag, 'owner/repo', fixture.root, assets, output,
                '26.3-fabric', new File(directory, 'legacy-selected.txt'),
                legacyRun(fixture, []), fetch, 'modrinth')
        assertTrue(new File(directory, 'legacy-selected.txt').text.contains('target=26.3-fabric'))
        assertThrows(IllegalArgumentException) {
            ReleaseChecks.prepareLegacyPublication(fixture.tag, 'owner/repo', fixture.root,
                    new File(directory, 'retry-assets'), new File(directory, 'retry.json'),
                    new File(directory, 'retry.txt'), 'modrinth', legacyRun(fixture, []), fetch,
                    [target: '26.3-fabric', digest: '0' * 64])
        }
        assertFalse(new File(directory, 'retry.txt').exists())
    }

    @Test
    void legacyPreflightRejectsWrongDigestAndTagBeforeMetadataWrite() {
        Map fixture = legacyFixture()
        Closure fetch = { String url, Map headers -> [[version: '26.3'], [name: 'fabric']] }
        File output = new File(directory, 'legacy-publication.json')
        assertThrows(IllegalArgumentException) {
            ReleaseChecks.prepareLegacyPublication(fixture.tag, 'owner/repo', fixture.root,
                    new File(directory, 'bad-digest-download'), output,
                    new File(directory, 'github.txt'), 'modrinth',
                    legacyRun(fixture, [], true), fetch)
        }
        assertFalse(output.exists())
        assertThrows(IllegalArgumentException) {
            ReleaseChecks.prepareLegacyPublication('v1.4.0+mc26.2', 'owner/repo', fixture.root,
                    new File(directory, 'wrong-tag-download'), output,
                    new File(directory, 'github.txt'), 'modrinth',
                    legacyRun(fixture, []), fetch)
        }
        assertFalse(output.exists())
    }
}
