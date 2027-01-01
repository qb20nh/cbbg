package cbbg.gradle

import groovy.json.JsonOutput
import org.gradle.api.GradleException
import org.gradle.api.logging.Logging

import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Duration

class Publication {
    private static final String SOURCES = 'sources'
    private static final String UTILITIES_SOURCES = 'utilities_sources'
    private static final String LIBRARY_SOURCES = 'library_sources'
    private static final String LIBRARY = 'library'
    private static final String UTILITIES = 'utilities'
    private static final String EVIDENCE = 'evidence'
    private static final String ARTIFACT = 'artifact'
    private static final String MODRINTH = 'modrinth'
    private static final String PROJECT_PATH = '/project/'
    private static final String GAME_VERSIONS = 'game_versions'
    private static final String CURSEFORGE = 'curseforge'

    private static final String MODRINTH_API = 'https://api.modrinth.com/v2'
    private static final String CURSEFORGE_API = 'https://minecraft.curseforge.com/api/game'

    static List<String> uploadKinds(Map record) {
        [ARTIFACT, SOURCES] + (record.containsKey(EVIDENCE) ? [EVIDENCE] : [])
    }

    static void requireUploadAllowed(Map metadata) {
        if (metadata.legacy != true) {
            ReleaseIdentity.parse(metadata.release as String).requireProduct('cbbg')
        }
        if (metadata.dry_run_only == true) {
            throw new GradleException('Draft publication metadata is dry-run only; refusing upload')
        }
    }

    static Map installMetadata(List<Map> specifications, Map runtimeLocks) {
        // CurseForge lists Legacy Fabric files under Fabric. Modrinth uses a distinct loader tag.
        Map loaderLabels = [fabric: 'Fabric', 'legacy-fabric': 'Fabric', forge: 'Forge', neoforge: 'NeoForge', quilt: 'Quilt']
        Map owner = specifications.first()
        List<String> loaders = specifications.collect { it.loader }.unique()
        // Forge 1.20.1 shares its JAR with the separately tested early NeoForge runtime.
        if (runtimeLocks?.containsKey('early-neoforge')) {
            loaders.add('neoforge')
        }
        if (loaders.any { !loaderLabels.containsKey(it) }) {
            throw new GradleException('Publishing metadata is not configured for ' + owner.id)
        }
        String project = owner.buildProfile == 'forge-legacy' ? PackageChecks.legacyForgeMixin(owner).id :
                [fabric: 'fabric-api', 'legacy-fabric': 'legacy-fabric-api'][owner.loader]
        String curseProject = project == 'mixinbooter' ? 'mixin-booter' : project
        [loaders: loaders, labels: loaders.collect { loaderLabels[it] }.unique(),
         requiredProjects: project ? [project] : [], relations: curseProject ? curseProject + ':requiredDependency' : '']
    }

    static Map metadata(File candidate, File sourceRoot, String notes) {
        if (!(notes instanceof String) || !notes.trim()) {
            throw new GradleException('Release notes are empty')
        }
        String before = CandidateFiles.sha256(candidate)
        CandidateManifest manifest = new CandidateManifest(candidate)
        manifest.identity.requireProduct('cbbg')
        if (!(manifest.data.selected_targets instanceof List) || manifest.data.selected_targets.isEmpty()) {
            throw new GradleException('Candidate requires an explicit target selection')
        }
        Map projects = projectIds(new File(sourceRoot, 'gradle.properties'))
        if (manifest.specifications.values().any { !it.implemented }) {
            throw new GradleException('Selected target is not implemented')
        }
        manifest.verifyPackages(sourceRoot)
        List<Map> tested = CoincidentalCompatibility.read(sourceRoot, manifest.identity, manifest.specifications.values())
        String shared = tested ? notes.replace(CoincidentalCompatibility.footnote(tested), '') : notes
        List<Map> records = []
        List<String> owners = manifest.data.selected_targets.collect {
            manifest.specifications[it].artifactOf ?: it
        }.unique()
        for (String id : owners) {
            Map target = manifest.records[id]
            Map specification = manifest.specifications[id]
            List<String> runtimes = [id] + manifest.data.selected_targets.findAll {
                it != id && manifest.specifications[it].artifactOf == id
            }
            List<Map> specifications = runtimes.collect { manifest.specifications[it] }
            Map install = installMetadata(specifications, target.client_tests.runtime_locks)
            List<Map> extra = tested.findAll { it.owner == id }
            String artifactNotes = ChangelogNotes.forPublication(shared, specifications)
            if (extra) artifactNotes = artifactNotes.trim() + CoincidentalCompatibility.footnote(extra) + '\n'
            List<String> minecraft = CoincidentalCompatibility.versions(specifications, target.artifact, install.loaders, extra)
            String version = CandidateManifest.packageVersion(manifest.data.release as String, specification)
            String channel = CandidateFiles.prerelease(manifest.data.release as String) ? 'beta' : 'release'
            records.add([
                    targets: runtimes, artifact: target.artifact, sources: target.sources,
                    modrinth: [project_id: projects.modrinth, version_number: version,
                               version_name: 'cbbg ' + version, version_type: channel,
                               game_versions: minecraft, loaders: install.loaders,
                               required_projects: install.requiredProjects, changelog: artifactNotes],
                    curseforge: [project_id: projects.curseforge, display_name: 'cbbg ' + version,
                                 release_type: channel,
                                 version_labels: minecraft + ['Java ' + specification.java] + install.labels + ['Environment:Client'],
                                 relations: install.relations,
                                 changelog: artifactNotes, changelog_type: 'markdown']
            ])
            if (target.containsKey('sbom')) {
                records.last().evidence = ReleaseEvidence.reference(manifest, id)
            }
            if (target.containsKey(LIBRARY)) {
                records.last().library = target.library
                records.last().library_sources = target.library_sources
                records.last().library_release = target.library_release
            }
            if (target.containsKey(UTILITIES)) {
                records.last().utilities = target.utilities
                records.last().utilities_sources = target.utilities_sources
            }
        }
        if (CandidateFiles.sha256(candidate) != before) {
            throw new GradleException('Candidate changed during metadata generation')
        }
        [schema: 1, release: manifest.data.release, source_commit: manifest.data.commit,
         manifest_sha256: before, release_notes: notes, records: records]
    }

    static List checkedRecord(File candidate, File metadataFile, String target, File sourceRoot) {
        String before = CandidateFiles.sha256(metadataFile)
        Object value = CandidateFiles.read(metadataFile)
        if (!(value instanceof Map) || !(value.records instanceof List)) {
            throw new GradleException('Invalid publishing metadata')
        }
        Map published = (Map) value
        List<Map> matches = published.records.findAll { it instanceof Map && it.targets instanceof List && it.targets[0] == target }
        if (matches.size() != 1) {
            throw new GradleException('Expected one publishing record for the selected target')
        }
        Map record = matches[0]
        Map expected = metadata(candidate, sourceRoot, published.release_notes ?: record.modrinth?.changelog)
        List<Map> expectedRecords = expected.records.findAll { it.targets[0] == target }
        if (expectedRecords.size() != 1 ||
                ['schema', 'release', 'source_commit', 'manifest_sha256'].any { published[it] != expected[it] } ||
                published.records.size() != expected.records.size() ||
                ['targets', ARTIFACT, SOURCES, UTILITIES, UTILITIES_SOURCES, LIBRARY, LIBRARY_SOURCES, 'library_release', EVIDENCE, MODRINTH].any { record[it] != expectedRecords[0][it] }) {
            throw new GradleException('Publishing metadata differs from the checked candidate')
        }
        Map curseforge = record.curseforge instanceof Map ? new LinkedHashMap(record.curseforge) : [:]
        curseforge.remove(GAME_VERSIONS)
        if (curseforge != expectedRecords[0].curseforge) {
            throw new GradleException('CurseForge metadata differs from the checked candidate')
        }
        for (int index = 0; index < expected.records.size(); index++) {
            Object item = published.records[index]
            if (!(item instanceof Map)) {
                throw new GradleException('Invalid publishing record')
            }
            Map normalized = new LinkedHashMap((Map) item)
            if (!(normalized.curseforge instanceof Map)) {
                throw new GradleException('Invalid CurseForge metadata')
            }
            normalized.curseforge = new LinkedHashMap(normalized.curseforge)
            normalized.curseforge.remove(GAME_VERSIONS)
            if (normalized != expected.records[index]) {
                throw new GradleException('Publishing metadata differs from the checked candidate')
            }
        }
        if (CandidateFiles.sha256(metadataFile) != before) {
            throw new GradleException('Publishing metadata changed during validation')
        }
        [expected, record, before]
    }

    static Map resolve(Map metadata, String services = 'both', Closure fetch = null,
                       String cfToken = System.getenv('CF_API_TOKEN')) {
        if (!(services in ['both', MODRINTH, CURSEFORGE])) {
            throw new GradleException('Invalid publishing service selection')
        }
        if (metadata.legacy != true) {
            ReleaseIdentity.parse(metadata.release as String).requireProduct('cbbg')
        }
        Map resolved = (Map) CandidateFiles.parse(new StringReader(JsonOutput.toJson(metadata)))
        List modrinthVersions = []
        List modrinthLoaders = []
        List curseforgeVersions = []
        List curseforgeTypes = []
        if (services in ['both', MODRINTH]) {
            modrinthVersions = request(fetch, MODRINTH_API + '/tag/game_version', [:]) as List
            modrinthLoaders = request(fetch, MODRINTH_API + '/tag/loader', [:]) as List
        }
        if (services in ['both', CURSEFORGE]) {
            if (!cfToken) {
                throw new GradleException('CF_API_TOKEN is required for CurseForge lookup')
            }
            Map headers = ['X-Api-Token': cfToken]
            curseforgeVersions = request(fetch, CURSEFORGE_API + '/versions', headers) as List
            curseforgeTypes = request(fetch, CURSEFORGE_API + '/version-types', headers) as List
        }
        for (Map record : (List<Map>) resolved.records) {
            Map modrinth = record.modrinth
            if (services in ['both', MODRINTH]) {
                if (!modrinthVersions.collect { it.version }.containsAll(modrinth.game_versions)) {
                    throw new GradleException('Modrinth does not recognize the selected Minecraft versions')
                }
                if (!modrinthLoaders.collect { it.name }.containsAll(modrinth.loaders)) {
                    throw new GradleException('Modrinth does not recognize the selected loaders')
                }
            }
            if (services in ['both', CURSEFORGE]) {
                record.curseforge.game_versions = curseforgeVersionIds(
                        modrinth.game_versions, record.curseforge.version_labels,
                        curseforgeVersions, curseforgeTypes)
            }
        }
        resolved
    }

    static List<String> curseforgeVersionIds(String mc, List labels, List versions, List types) {
        curseforgeVersionIds([mc], labels, versions, types)
    }

    static List<String> curseforgeVersionIds(List<String> minecraft, List labels, List versions, List types) {
        List<String> ids = []
        for (String label : labels) {
            int colon = label.indexOf(':')
            String typeName = colon >= 0 ? label.substring(0, colon) : null
            String name = colon >= 0 ? label.substring(colon + 1) : label
            List<Map> matches = versions.findAll { it.name == name || it.slug == name }
            if (typeName != null) {
                Set typeIds = types.findAll { it.name == typeName || it.slug == typeName }.collect { it.id } as Set
                matches = matches.findAll { typeIds.contains(it.gameVersionTypeID) }
            } else if (minecraft.contains(name)) {
                Set typeIds = types.findAll { Map type ->
                    (type.slug instanceof String && type.slug.startsWith('minecraft-')) ||
                            (type.name instanceof String && type.name ==~ /^Minecraft(\s.*)?$/)
                }.collect { it.id } as Set
                matches = matches.findAll { typeIds.contains(it.gameVersionTypeID) }
            }
            if (matches.size() != 1) {
                throw new GradleException("CurseForge label '${label}' resolved to ${matches.size()} entries; refusing partial metadata")
            }
            ids.add(matches[0].id.toString())
        }
        ids
    }

    // Only share reads within this preflight. Each actual upload gets a fresh plan.
    static List<Map> planAll(File assets, File metadataFile, File sourceRoot, Closure fetch = null) {
        String before = CandidateFiles.sha256(metadataFile)
        def metadata = CandidateFiles.read(metadataFile)
        if (!(metadata instanceof Map) || metadata.schema != 1 || !(metadata.records instanceof List) ||
                !metadata.records || !(metadata.records[0]?.targets instanceof List) || !metadata.records[0].targets) {
            throw new GradleException('Expected non-empty publishing metadata')
        }
        File candidate = metadata.legacy == true ? null : new File(assets, 'candidate.json')
        // checkedRecord validates the entire ordered set against the release, including other owners.
        List checked = candidate == null ? LegacyPublication.checkedRecord(metadataFile, sourceRoot, assets)
                : checkedRecord(candidate, metadataFile, metadata.records[0].targets[0] as String, sourceRoot)
        if (checked[2] != before) {
            throw new GradleException('Publishing metadata changed during validation')
        }
        Map responses = [:]
        Closure lookup = { String url -> responses.computeIfAbsent(url) { request(fetch, it, [:]) } }
        metadata.records.collect { Map record ->
            planChecked(candidate, metadataFile, assets, [checked[0], record, before], lookup, null)
        }
    }

    static Map plan(File candidate, File metadataFile, String target, File sourceRoot,
                    Closure fetch = null, File legacyAssets = null, String uploadedVersionId = null) {
        if (uploadedVersionId != null && !(uploadedVersionId ==~ /[A-Za-z0-9]+/)) {
            throw new GradleException('Invalid Modrinth version ID')
        }
        if (candidate == null && legacyAssets == null) {
            throw new GradleException('Modrinth plan requires a candidate or legacy assets')
        }
        List checked = candidate != null
                ? checkedRecord(candidate, metadataFile, target, sourceRoot)
                : LegacyPublication.checkedRecord(metadataFile, sourceRoot, legacyAssets)
        if (checked[1].targets[0] != target) {
            throw new GradleException('Publishing target differs from selected target')
        }
        planChecked(candidate, metadataFile, candidate != null ? candidate.parentFile : legacyAssets,
                checked, fetch, uploadedVersionId)
    }

    private static Map planChecked(File candidate, File metadataFile, File assets, List checked,
                                   Closure fetch, String uploadedVersionId) {
        Map expected = (Map) checked[0]
        Map record = (Map) checked[1]
        String metadataHash = (String) checked[2]
        String target = record.targets[0]
        Map upload = record.modrinth
        List<String> kinds = uploadKinds(record)
        Map project = request(fetch, MODRINTH_API + PROJECT_PATH + segment(upload.project_id), [:]) as Map
        if (project.id != upload.project_id || !(project.slug instanceof String) ||
                !(project.slug ==~ /[\w-]+/)) {
            throw new GradleException('Unexpected Modrinth project')
        }
        Object versionResponse
        if (uploadedVersionId != null) {
            Object uploaded = request(fetch, MODRINTH_API + '/version/' + segment(uploadedVersionId), [:])
            if (!(uploaded instanceof Map) || uploaded.id != uploadedVersionId ||
                    uploaded.version_number != upload.version_number) {
                throw new GradleException('Unexpected Modrinth upload response')
            }
            versionResponse = [uploaded]
        } else {
            versionResponse = request(fetch, MODRINTH_API + PROJECT_PATH + segment(project.id) + '/version', [:])
        }
        if (!(versionResponse instanceof List) ||
                versionResponse.any { !(it instanceof Map) || !(it.version_number instanceof String) }) {
            throw new GradleException('Invalid Modrinth version list')
        }
        List matches = versionResponse.findAll { it.version_number == upload.version_number }
        if (matches.size() > 1) {
            throw new GradleException('Multiple Modrinth versions use the requested version number')
        }
        Map result = [schema: 1, service: MODRINTH, target: target,
                      metadata_sha256: metadataHash,
                      project_id: project.id, version_number: upload.version_number,
                      artifact: record.artifact, sources: record.sources, action: 'upload']
        if (record.containsKey(EVIDENCE)) {
            result.evidence = record.evidence
        }
        if (candidate != null) {
            result.manifest_sha256 = expected.manifest_sha256
        }
        if (!matches.isEmpty()) {
            Map existing = matches[0]
            Map fields = [project_id: project.id, name: upload.version_name,
                    version_number: upload.version_number, version_type: upload.version_type,
                    status: 'listed']
            List<String> changelogs = [upload.changelog]
            if (uploadedVersionId == null && candidate != null) {
                CandidateManifest manifest = new CandidateManifest(candidate)
                changelogs.add(ChangelogNotes.forTargets(expected.release_notes as String,
                        record.targets.collect { manifest.specifications[it] }))
            }
            if (fields.any { key, value -> existing[key] != value } || !changelogs.contains(existing.changelog)) {
                throw new GradleException('Existing Modrinth version has different metadata')
            }
            for (String key : ['loaders', GAME_VERSIONS]) {
                if (!(existing[key] instanceof List) || existing[key].toSorted() != upload[key].toSorted()) {
                    throw new GradleException('Existing Modrinth version has different ' + key)
                }
            }
            List<List> dependencies = []
            for (String id : upload.required_projects) {
                Map dependency = request(fetch, MODRINTH_API + PROJECT_PATH + segment(id), [:]) as Map
                if (!(dependency.id instanceof String) || !(dependency.id ==~ /[A-Za-z0-9]+/)) {
                    throw new GradleException('Invalid Modrinth dependency project')
                }
                dependencies.add([dependency.id, null, null, 'required'])
            }
            if (!(existing.dependencies instanceof List) || existing.dependencies.any { !(it instanceof Map) }) {
                throw new GradleException('Invalid Modrinth dependencies')
            }
            List<List> actual = existing.dependencies.collect {
                [it.project_id, it.version_id, it.file_name, it.dependency_type]
            }
            if (actual.size() != dependencies.size() || actual.toSet() != dependencies.toSet()) {
                throw new GradleException('Existing Modrinth version has different dependencies')
            }
            List<String> checkedKinds = kinds
            if (uploadedVersionId == null && existing.files instanceof List && existing.files.size() != kinds.size()) {
                checkedKinds = [ARTIFACT, SOURCES] +
                        (record.containsKey(UTILITIES) ? [UTILITIES, UTILITIES_SOURCES] : []) +
                        (record.containsKey(LIBRARY) ? [LIBRARY, LIBRARY_SOURCES] : []) +
                        (record.containsKey(EVIDENCE) ? [EVIDENCE] : [])
            }
            if (!(existing.files instanceof List) || existing.files.size() != checkedKinds.size()) {
                throw new GradleException('Existing Modrinth version has different files')
            }
            for (String kind : checkedKinds) {
                File file = CandidateFiles.checked(assets, (Map) record[kind])
                List fileMatches = existing.files.findAll { it instanceof Map && it.filename == file.name }
                if (fileMatches.size() != 1) {
                    throw new GradleException('Existing Modrinth version has different filenames')
                }
                Map item = fileMatches[0]
                String sha512 = digest(file, 'SHA-512')
                List fileTypes = [null]
                if (kind == SOURCES) {
                    fileTypes = ['sources-jar']
                }
                else if (kind in [UTILITIES_SOURCES, LIBRARY_SOURCES]) {
                    fileTypes = [null, 'sources-jar']
                }
                else if (kind in [UTILITIES, LIBRARY]) {
                    fileTypes = [null, 'other']
                }
                else if (kind == EVIDENCE && uploadedVersionId == null) {
                    fileTypes = [null, 'signature']
                }
                String label = "Modrinth ${expected.release}"
                if (item.hashes?.sha512 != sha512) {
                    String remoteHash = item.hashes?.sha512 ==~ /[0-9a-fA-F]{128}/ ? item.hashes.sha512 : 'missing or invalid'
                    throw new GradleException("${label} file differs from candidate: ${file.name} " +
                            "(SHA-512 expected ${sha512}, actual ${remoteHash})")
                }
                if (item.primary != (kind == ARTIFACT) || !fileTypes.contains(item.file_type)) {
                    throw new GradleException("${label} file differs from candidate: ${file.name} (primary flag or file type)")
                }
                Logging.getLogger(Publication).lifecycle('{} {} SHA-512 matched: {}', label, file.name, sha512)
            }
            if (!(existing.id instanceof String) || !(existing.id ==~ /[A-Za-z0-9]+/)) {
                throw new GradleException('Invalid Modrinth version ID')
            }
            result.action = 'reuse'
            result.version_id = existing.id
            result.url = 'https://modrinth.com/mod/' + project.slug + '/version/' + existing.id
        }
        kinds.each { CandidateFiles.checked(assets, (Map) record[it]) }
        if ((candidate != null && CandidateFiles.sha256(candidate) != expected.manifest_sha256) ||
                CandidateFiles.sha256(metadataFile) != metadataHash) {
            throw new GradleException('Candidate or publishing metadata changed during the Modrinth check')
        }
        result
    }

    private static Map projectIds(File properties) {
        List<String> lines = properties.readLines('UTF-8')
        Map result = [:]
        [[key: 'modrinth_project_id', pattern: /[A-Za-z0-9]+/, name: MODRINTH],
         [key: 'curseforge_project_id', pattern: /[1-9][0-9]*/, name: CURSEFORGE]].each { item ->
            List<String> matches = lines.findAll { it.startsWith(item.key + '=') }
                    .collect { it.substring(item.key.length() + 1) }
            if (matches.size() != 1 || !(matches[0] ==~ item.pattern)) {
                throw new GradleException('Invalid publishing project: ' + item.key)
            }
            result[item.name] = matches[0]
        }
        result
    }

    private static Object request(Closure fetch, String url, Map<String, String> headers) {
        if (fetch != null) {
            return fetch.maximumNumberOfParameters > 1 ? fetch.call(url, headers) : fetch.call(url)
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).GET()
        headers.each { key, value -> builder.header(key, value) }
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build()
        HttpRequest request = builder.build()
        for (int attempt = 1; ; attempt++) {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString())
            int status = response.statusCode()
            if (status >= 200 && status < 300) {
                return CandidateFiles.parse(new StringReader(response.body()))
            }
            if (!(status in [500, 502, 503, 504]) || attempt == 3) {
                throw new GradleException('Publishing lookup failed: HTTP ' + status + ' ' + url +
                        ' after ' + attempt + ' attempts')
            }
            long delay = attempt * 1000L
            Logging.getLogger(Publication).warn('Publishing lookup returned HTTP {}; retrying in {}s (attempt {}/3): {}',
                    status, attempt, attempt + 1, url)
            Thread.sleep(delay)
        }
    }

    private static String segment(String value) {
        URLEncoder.encode(value, 'UTF-8').replace('+', '%20')
    }

    private static String digest(File file, String algorithm) {
        MessageDigest hash = MessageDigest.getInstance(algorithm)
        file.withInputStream { stream ->
            byte[] buffer = new byte[65536]
            int size
            while ((size = stream.read(buffer)) != -1) {
                hash.update(buffer, 0, size)
            }
        }
        hash.digest().encodeHex().toString()
    }
}
