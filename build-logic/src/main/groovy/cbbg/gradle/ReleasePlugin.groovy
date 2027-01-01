package cbbg.gradle

import groovy.json.JsonOutput
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.process.ExecOperations
import javax.inject.Inject
import java.time.Duration

class ReleasePlugin implements Plugin<Project> {
    private static final String ASSETS_KEY = 'assets'
    private static final String PUBLICATION_METADATA_PROPERTY = 'publicationMetadata'
    private static final String GITHUB_OUTPUT_PROPERTY = 'githubOutput'
    private static final String UTF8 = 'UTF-8'
    private static final String TARGET_PROPERTY = 'target'
    private static final String OUTPUT_PROPERTY = 'output'
    private static final String CANDIDATE_PROPERTY = 'candidate'
    private static final String RELEASE = 'release'
    private static final String TARGETS_PROPERTY = 'targets'
    private static final String CURSEFORGE_FILES_URL = 'https://www.curseforge.com/minecraft/mc-mods/cbbg/files/'

    private final ExecOperations execOperations

    @Inject ReleasePlugin(ExecOperations execOperations) { this.execOperations = execOperations }

    void apply(Project project) {
        def required = { String name ->
            def value = project.providers.gradleProperty(name).orNull
            if (!value) { throw new GradleException('Missing -P' + name + '. ' +
                    project.gradle.startParameter.taskNames.join(', ') + ' requires -P' + name + '=<value>. See the release commands in CONTRIBUTING.md.') }
            value
        }
        def input = { String name -> project.file(required(name)).canonicalFile }
        def source = { project.file(project.providers.gradleProperty('sourceRoot').getOrElse(project.rootDir.absolutePath)).canonicalFile }
        def results = {
            project.properties.findAll { key, value -> key.startsWith('results.') }
                    .collectEntries { key, value -> [(key.substring('results.'.length())): project.file(value.toString()).canonicalPath] }
        }
        Closure run = { List<String> command, File directory ->
            def stdout = new ByteArrayOutputStream()
            def stderr = new ByteArrayOutputStream()
            def result = execOperations.exec {
                workingDir directory ?: project.rootDir
                commandLine command
                standardOutput = stdout
                errorOutput = stderr
                ignoreExitValue = true
            }
            if (result.exitValue != 0) {
                throw new GradleException(command[0] + ' failed: ' + stderr.toString(UTF8).trim())
            }
            stdout.toString(UTF8)
        }
        def local = {
            if ('true'.equalsIgnoreCase(System.getenv('CI'))) {
                throw new GradleException('Candidate runtime acceptance and finalization run locally. Download the candidate and run this task from a local checkout with the packaged test results; CI only builds the candidate.')
            }
        }
        def task = { String name, String description, Closure action ->
            project.tasks.register(name) {
                group = 'distribution'
                delegate.description = description
                timeout = Duration.ofMinutes(15)
                // Remote checks and publication are never restored from build outputs.
                outputs.upToDateWhen { false }
                doLast(action)
            }
        }
        task('releaseIdentity', 'Resolve the shared release product and tag identity.') {
            ReleaseIdentity identity = ReleaseIdentity.parse(required(RELEASE))
            String expected = project.providers.gradleProperty('requireProduct').orNull
            if (expected != null) {
                identity.requireProduct(expected)
            }
            File output = input(OUTPUT_PROPERTY)
            output.parentFile.mkdirs()
            output.setText(JsonOutput.toJson([product: identity.product, version: identity.version,
                    title: identity.releaseTitle, prerelease: identity.prerelease,
                    changelog_path: identity.changelogPath]) + '\n', UTF8)
        }
        task('releaseNotes', 'Select shared and target-specific changelog notes for a release.') {
            String tag = required(RELEASE)
            ReleaseIdentity identity = ReleaseIdentity.parse(tag)
            if (project.providers.gradleProperty(TARGETS_PROPERTY).isPresent() && project.providers.gradleProperty(TARGET_PROPERTY).isPresent()) {
                throw new GradleException('Use either -Ptarget or -Ptargets')
            }
            String selection = project.providers.gradleProperty(TARGETS_PROPERTY).orElse(project.providers.gradleProperty(TARGET_PROPERTY)).orNull
            if (!selection) {
                throw new GradleException('Release notes require an explicit target selection. Use -Ptarget=<id> for one runtime or -Ptargets=<id,id> for a shared release; IDs are listed in targets.json.')
            }
            List<Map> targets = TargetCatalog.read(new File(source(), 'targets.json')).select(selection)
            CandidateFiles.releaseTargets(tag, targets)
            String notes = ChangelogNotes.select(new File(source(), identity.changelogPath), identity.version, targets)
            List<Map> extra = CoincidentalCompatibility.read(source(), identity, targets)
            if (extra) notes = notes.trim() + CoincidentalCompatibility.footnote(extra) + '\n'
            File output = input(OUTPUT_PROPERTY)
            output.parentFile.mkdirs()
            output.setText(notes, UTF8)
        }
        task('retrace', 'Decode a crash with its release mapping.') {
            RetraceLog.translate(input(CANDIDATE_PROPERTY), required(TARGET_PROPERTY), input('crash'), input(OUTPUT_PROPERTY))
        }
        task('verifyLibraryDependencies', 'Verify and bind library draft or immutable dependency provenance before candidate attestation.') {
            File manifest = input(CANDIDATE_PROPERTY)
            File output = input(OUTPUT_PROPERTY)
            if (output.exists() || output.toPath().startsWith(manifest.parentFile.toPath())) {
                throw new GradleException('Choose a new library verification report path outside the candidate directory')
            }
            if (new File(manifest.parentFile, 'provenance.jsonl').exists()) {
                throw new GradleException('Bind library dependencies before candidate attestation; rebuild an unattested candidate before retrying.')
            }
            CandidateManifest candidate = new CandidateManifest(manifest)
            candidate.identity.requireProduct('cbbg')
            Map report = ReleaseChecks.verifyLibraryDependencies(candidate, required('repo'), source(), run, true, true)
            ReproducibleText.writeJson(manifest, candidate.data)
            File checksums = new File(manifest.parentFile, 'SHA256SUMS')
            checksums.setText(manifest.parentFile.listFiles().findAll { it.name != 'SHA256SUMS' }
                    .sort { it.name }.collect { CandidateFiles.sha256(it) + '  ' + it.name }.join('\n') + '\n', UTF8)
            CandidateFiles.writeNew(output, report)
        }
        task('verifyProvenance', 'Check candidate build attestations.') {
            CandidateFiles.writeNew(input(OUTPUT_PROPERTY), ReleaseChecks.provenance(
                    input(CANDIDATE_PROPERTY), input('bundle'), required('repo'), run))
        }
        task('packageReleaseEvidence', 'Package SBOM, mappings and GitHub build provenance.') {
            File manifest = input(CANDIDATE_PROPERTY)
            Map report = ReleaseChecks.provenance(manifest, new File(manifest.parentFile, 'provenance.jsonl'), required('repo'), run)
            if (project.providers.gradleProperty(OUTPUT_PROPERTY).isPresent()) {
                CandidateFiles.writeNew(input(OUTPUT_PROPERTY), report)
            }
            CandidateManifest candidate = new CandidateManifest(manifest)
            candidate.records.keySet().each { ReleaseEvidence.assemble(candidate, it) }
        }
        task('preparePublicReleaseAssets', 'Select public files from a verified candidate.') {
            ReleaseChecks.preparePublicAssets(input(CANDIDATE_PROPERTY), input(OUTPUT_PROPERTY))
        }
        project.tasks.register('runCandidateAcceptance') {
            group = 'distribution'
            description = 'Run and resume the packaged Fabric candidate acceptance matrix locally.'
            outputs.upToDateWhen { false }
            doLast {
                local()
                File manifest = input(CANDIDATE_PROPERTY)
                File output = input(OUTPUT_PROPERTY)
                def paths = { String prefix ->
                    project.properties.findAll { key, value -> key.startsWith(prefix + '.') }
                            .collectEntries { key, value -> [(key.substring(prefix.length() + 1)): project.file(value.toString()).canonicalFile] }
                }
                def optional = { String name ->
                    String value = project.providers.gradleProperty(name).orNull
                    value ? project.file(value).canonicalFile : null
                }
                File weston = System.getenv('PATH').tokenize(File.pathSeparator)
                        .collect { new File(it, 'weston') }.find { it.canExecute() }
                String xDisplay = project.providers.gradleProperty('acceptanceXDisplay').orNull
                String xdgRuntime = System.getenv('XDG_RUNTIME_DIR')
                String selection = project.providers.gradleProperty(TARGETS_PROPERTY).orElse(project.providers.gradleProperty(TARGET_PROPERTY)).orNull
                if (project.providers.gradleProperty(TARGETS_PROPERTY).isPresent() && project.providers.gradleProperty(TARGET_PROPERTY).isPresent()) {
                    throw new GradleException('Use either -Ptarget or -Ptargets')
                }
                Map options = [root: source(), candidate: manifest, output: output,
                               reuse: ([optional('acceptanceReuse')] + paths('acceptanceReuse').values()).findAll { it != null },
                               python: project.file(required('acceptancePython')).absoluteFile,
                               java8: optional('acceptanceJava8'), java17: optional('acceptanceJava17'),
                               java21: optional('acceptanceJava21'),
                               java25: optional('acceptanceJava25'),
                               weston: weston, eglVendor: optional('acceptanceEglVendorFile'),
                               xDisplay: xDisplay, displayDirectory: xdgRuntime ? new File(xdgRuntime) : null,
                               sharedRuntime: optional('acceptanceSharedRuntime'), runtimes: paths('acceptanceRuntime'),
                               gametestApis: paths('acceptanceGametestApi'), seedCaches: paths('acceptanceSeedZeroCache'),
                               workers: project.providers.gradleProperty('acceptanceWorkers').getOrElse('1').toInteger()]
                options.cacheDecision = { String id, List cell, String decision, String reason ->
                    project.logger.lifecycle('Acceptance cache: {} {} {}{}', id, cell, decision,
                            reason == null ? '' : ': ' + reason)
                }
                if (selection != null) {
                    options.targets = selection.split(',', -1).toList()
                }
                FabricCandidateAcceptance.execute(options, run) { Map spec ->
                    project.logger.lifecycle('Candidate acceptance: {} {} {} (scenario={}, startup={}, restart={})',
                            spec.target.id, spec.profile, spec.backend, spec.classicScenario, spec.startupMode, spec.restart)
                    FabricCompatibilityProbe.execute(spec) { List command, File log ->
                        def stdout = new ByteArrayOutputStream()
                        def stderr = new ByteArrayOutputStream()
                        def result = execOperations.exec {
                            commandLine command.collect { it.toString() }
                            workingDir spec.root as File
                            standardOutput = stdout
                            errorOutput = stderr
                            ignoreExitValue = true
                        }
                        log.text = stdout.toString(UTF8) + stderr.toString(UTF8)
                        result.exitValue
                    }
                }
                project.logger.lifecycle('Candidate acceptance indexes: {}/<target>/results.json', output)
            }
        }
        def acceptanceReview = {
            if (!project.hasProperty('acceptanceReview')) {
                return [:]
            }
            [file: input('acceptanceReview'), sha256: required('acceptanceReviewSha256'),
             previous: input('previousCandidate'), verifier: project.file('scripts/publication_reuse.py')]
        }
        task('verifyCandidate', 'Check packaged candidate and complete local runtime results.') {
            local()
            File output = input(OUTPUT_PROPERTY)
            if (output.exists()) {
                throw new GradleException("Validation output already exists: ${output}. Choose a new -Poutput=<file> for this verification.")
            }
            CandidateFiles.writeNew(output, ReleaseChecks.verify(input(CANDIDATE_PROPERTY), results(), input('bundle'),
                    source(), required('repo'), run, acceptanceReview()))
        }
        ['checkRelease', 'publishRelease'].each { name ->
            task(name, name == 'checkRelease' ? 'Check a GitHub draft against local acceptance results.' :
                    'Publish a verified GitHub draft after explicit approval.') {
                local()
                ReleaseChecks.finalizeCandidate(input(CANDIDATE_PROPERTY), results(), source(), required('repo'),
                        required(RELEASE), input('notes'), input(OUTPUT_PROPERTY), name == 'publishRelease', run, acceptanceReview())
            }
        }
        task('preparePublication', 'Check immutable release files and prepare service metadata.') {
            String tag = required(RELEASE)
            String dryRun = project.providers.gradleProperty('dryRun').getOrElse('false')
            if (!(dryRun in ['true', 'false'])) {
                throw new GradleException('Expected -PdryRun=true or false')
            }
            def arguments = [tag, required('repo'), source(), input(ASSETS_KEY), input(OUTPUT_PROPERTY),
                             input(GITHUB_OUTPUT_PROPERTY), project.providers.gradleProperty('services').getOrElse('both'), run]
            Map selection = [:]
            if (project.providers.gradleProperty('publicationTarget').present || project.providers.gradleProperty('preflightDigest').present) {
                selection = [target: required('publicationTarget'), digest: required('preflightDigest')]
            }
            if (tag.contains('+mc') && !CandidateFiles.targetedRelease(tag)) {
                ReleaseChecks.prepareLegacyPublication(*(arguments + [null, selection]))
            } else {
                String snapshot = project.providers.environmentVariable('CBBG_VERIFIED_DRAFT').orNull
                Map draft = snapshot ? CandidateFiles.parse(new StringReader(snapshot)) as Map : null
                ReleaseChecks.preparePublication(*(arguments + [null, dryRun == 'true', selection, draft]))
            }
        }
        task('selectPublication', 'Recheck release files and select one artifact for upload.') {
            ReleaseChecks.selectPublication(required(RELEASE), required('repo'), source(), input(ASSETS_KEY),
                    input(PUBLICATION_METADATA_PROPERTY), required(TARGET_PROPERTY), input(GITHUB_OUTPUT_PROPERTY), run,
                    null, project.providers.gradleProperty('services').getOrElse('both'))
        }
        task('planModrinthUploads', 'Check every Modrinth retry plan without uploading.') {
            Publication.planAll(input(ASSETS_KEY), input(PUBLICATION_METADATA_PROPERTY), source()).each { plan ->
                project.logger.lifecycle('Modrinth {}: {} {}', plan.target, plan.action, plan.version_number)
            }
        }
        task('planCurseForgeUploads', 'Check saved receipts and select one complete CurseForge upload family.') {
            File metadataFile = input(PUBLICATION_METADATA_PROPERTY)
            Map metadata = CandidateFiles.read(metadataFile)
            String selected = project.providers.gradleProperty(TARGET_PROPERTY).orNull
            List<String> owners = metadata.records.collect { it.targets[0] as String }
            String resumeRun = project.providers.gradleProperty('curseforgeResumeRun').getOrElse('')
            if (resumeRun && !(resumeRun ==~ /[1-9][0-9]*/)) {
                throw new GradleException('Expected a numeric -PcurseforgeResumeRun')
            }
            String confirmations = project.providers.gradleProperty('curseforgeUnattemptedTargets').getOrElse('')
            List<String> unattempted = confirmations ? confirmations.split(',', -1).collect { it.trim() } : []
            if (unattempted && (!resumeRun || unattempted.size() != unattempted.unique(false).size() ||
                    unattempted.any { !owners.contains(it) })) {
                throw new GradleException('Confirm unattempted artifact owners from this release only, once each, with a CurseForge resume run')
            }
            List<String> targets = selected ? [selected] : owners
            String jobsFile = project.providers.gradleProperty('curseforgeResumeJobs').orNull
            Map resumeEvidence = resumeRun && jobsFile
                    ? [run_id: resumeRun, pages: CandidateFiles.read(project.file(jobsFile))] : [:]
            targets.each { target ->
                Map plan = CurseForgeUploads.plan(metadataFile, input('curseforgeReceipts'), input(ASSETS_KEY), target,
                        !resumeRun.isEmpty(), unattempted.contains(target), resumeEvidence, source())
                if (selected) {
                    CandidateFiles.writeNew(input(OUTPUT_PROPERTY), plan)
                    File githubOutput = input(GITHUB_OUTPUT_PROPERTY)
                    githubOutput.withWriterAppend(UTF8) { writer ->
                        ['file_path', 'additional_files', 'parent_file_id', 'display_name', 'receipt', 'manual_release'].each { key ->
                            String delimiter = 'CF_' + UUID.randomUUID().toString()
                            writer.write(key + '<<' + delimiter + '\n' + plan[key] + '\n' + delimiter + '\n')
                        }
                    }
                }
                project.logger.lifecycle('CurseForge {}: {}', target, plan.receipt ? 'resume saved upload' :
                        plan.parent_file_id ? 'attach files to ' + plan.parent_file_id : 'upload new family')
            }
        }
        task('recordCurseForgeUpload', 'Save the CurseForge file ID with the submitted metadata.') {
            String identifier = required('fileId')
            if (!(identifier ==~ /[0-9]+/) || new BigInteger(identifier) <= 0) {
                throw new GradleException('CurseForge returned no valid file ID; check the project before retrying')
            }
            String sourcesIdentifier = project.providers.gradleProperty('sourcesFileId').orNull
            if (sourcesIdentifier != null &&
                    (!(sourcesIdentifier ==~ /[0-9]+/) || new BigInteger(sourcesIdentifier) <= 0)) {
                throw new GradleException('CurseForge returned no valid sources file ID; check the project before retrying')
            }
            String evidenceIdentifier = project.providers.gradleProperty('evidenceFileId').orNull
            if (evidenceIdentifier != null &&
                    (!(evidenceIdentifier ==~ /[0-9]+/) || new BigInteger(evidenceIdentifier) <= 0)) {
                throw new GradleException('CurseForge returned no valid evidence file ID; check the project before retrying')
            }
            File metadataFile = input(PUBLICATION_METADATA_PROPERTY)
            Map metadata = CandidateFiles.read(metadataFile)
            if (!(metadata.records instanceof List)) {
                throw new GradleException('Expected publication records')
            }
            String selected = project.providers.gradleProperty(TARGET_PROPERTY).orNull
            List<Map> matches = selected ? metadata.records.findAll { it.targets?.contains(selected) } : metadata.records
            if (matches.size() != 1) {
                throw new GradleException('Select one publication record with -Ptarget')
            }
            Map record = matches[0]
            Map result = [release: metadata.release, source_commit: metadata.source_commit,
                          targets: record.targets, artifact: record.artifact,
                          metadata_sha256: CandidateFiles.sha256(metadataFile), file_id: identifier,
                          url: CURSEFORGE_FILES_URL + identifier]
            if (sourcesIdentifier != null) {
                if (!(record.sources instanceof Map)) {
                    throw new GradleException('Missing sources publication record')
                }
                result.sources = record.sources
                result.sources_file_id = sourcesIdentifier
                result.sources_url = CURSEFORGE_FILES_URL + sourcesIdentifier
            }
            if (evidenceIdentifier != null) {
                if (!(record.evidence instanceof Map)) {
                    throw new GradleException('Missing evidence publication record')
                }
                result.evidence = record.evidence
                result.evidence_file_id = evidenceIdentifier
                result.evidence_url = CURSEFORGE_FILES_URL + evidenceIdentifier
            }
            [utilities: 'utilitiesFileId', utilities_sources: 'utilitiesSourcesFileId',
             library: 'libraryFileId', library_sources: 'librarySourcesFileId'].each { kind, property ->
                String fileIdentifier = project.providers.gradleProperty(property).orNull
                if (fileIdentifier != null) {
                    if (!(fileIdentifier ==~ /[0-9]+/) || new BigInteger(fileIdentifier) <= 0) {
                        throw new GradleException('CurseForge returned no valid ' + kind + ' file ID; check the project before retrying')
                    }
                    if (!(record[kind] instanceof Map)) {
                        throw new GradleException('Missing ' + kind + ' publication record')
                    }
                    result[kind] = record[kind]
                    result[kind + '_file_id'] = fileIdentifier
                    result[kind + '_url'] = CURSEFORGE_FILES_URL + fileIdentifier
                }
            }
            CandidateFiles.writeNew(input(OUTPUT_PROPERTY), result)
            project.logger.lifecycle(result.url as String)
        }
        task('selectChecks', 'Select development checks from Git changes.') {
            String base = required('base')
            String head = project.providers.gradleProperty('head').getOrElse('HEAD')
            Map report
            if (base ==~ /0+/) {
                String commit = run(['git', 'rev-parse', '--verify', '--end-of-options', head + '^{commit}'], project.rootDir).trim()
                def catalog = new TargetCatalog(CandidateFiles.parse(new StringReader(
                        run(['git', 'show', commit + ':targets.json'], project.rootDir))) as Map)
                report = [base: null, head: commit] + ChangeImpact.select(catalog, ['<initial-push>'], true)
            } else {
                report = ChangeImpact.compare(project.rootDir, base, head, true)
            }
            def catalog = new TargetCatalog(CandidateFiles.parse(new StringReader(
                    run(['git', 'show', report.head + ':targets.json'], project.rootDir))) as Map)
            boolean submitGraphs = project.providers.environmentVariable('GITHUB_EVENT_NAME').orNull == 'push'
            report.ci = ChangeImpact.ci(catalog, report, submitGraphs)
            List<String> selectedBuilds = report.ci.matrix.include*.id
            List<String> availableBuilds = catalog.matrix(catalog.defaults()*.id.join(','))*.id
            project.logger.lifecycle('Selected target builds: {}', selectedBuilds.join(', ') ?: 'none')
            project.logger.lifecycle('Skipped target builds: {}', (availableBuilds - selectedBuilds).join(', ') ?: 'none')
            File output = input(OUTPUT_PROPERTY)
            output.parentFile.mkdirs()
            output.setText(JsonOutput.prettyPrint(JsonOutput.toJson(report)) + '\n', UTF8)
            def githubOutput = project.providers.gradleProperty(GITHUB_OUTPUT_PROPERTY).orNull
            if (githubOutput) {
                project.file(githubOutput).withWriterAppend(UTF8) { writer ->
                    report.ci.each { key, value -> writer.write(key + '=' + JsonOutput.toJson(value) + '\n') }
                }
            }
        }
        task('checkHotfix', 'Check selected targets against explicit prior release manifests.') {
            List<File> baselines = required('baselines').split(',', -1).collect { value ->
                if (!value) {
                    throw new GradleException('Empty baseline manifest path')
                }
                project.file(value)
            }
            String selected = project.providers.gradleProperty(TARGETS_PROPERTY).orElse(project.providers.gradleProperty(TARGET_PROPERTY)).orNull
            if (!selected) {
                throw new GradleException('Hotfix requires an explicit -Ptargets selection')
            }
            Map report = ChangeImpact.hotfix(project.rootDir,
                    project.providers.gradleProperty('head').getOrElse('HEAD'), baselines, selected.split(',', -1).toList())
            CandidateFiles.writeNew(input(OUTPUT_PROPERTY), report)
        }
    }
}
