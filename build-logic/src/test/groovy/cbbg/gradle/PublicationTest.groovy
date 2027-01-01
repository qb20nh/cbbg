package cbbg.gradle

import groovy.json.JsonOutput
import org.gradle.api.GradleException
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import java.security.MessageDigest
import java.util.zip.ZipFile

import static org.junit.jupiter.api.Assertions.*

class PublicationTest {
    @TempDir File directory
    Map fixture
    File publication

    @BeforeEach
    void setUp() {
        fixture = CandidateFixture.create(directory)
        publication = new File(directory, 'publication.json')
    }

    private Map metadata() { Publication.metadata(fixture.file, fixture.root, 'Release notes') }

    private void writeMetadata(Map value) { publication.text = JsonOutput.toJson(value) }

    private static void fails(String message, Closure operation) {
        GradleException error = assertThrows(GradleException) { operation.call() }
        assertTrue(error.message.contains(message), error.message)
    }

    @Test
    void extraGameVersionsRequireReviewedResultsForTheExactPublishedJar() {
        fixture = CandidateFixture.create(new File(directory, 'patch'), true, false, '26.3', '~26.3')
        File tests = new File(fixture.root, 'runtime-locks/coincidental/1.4.0.json')
        assertTrue(tests.parentFile.mkdirs())
        Map test = [target: '26.3-fabric', minecraft: '26.3.1',
                    artifact_sha256: fixture.record.artifact.sha256, receipt_sha256: 'a' * 64]
        tests.text = JsonOutput.toJson([test])
        Map record = metadata().records[0]
        assertEquals(['26.3-fabric'], record.targets)
        assertEquals(['26.3', '26.3.1'], record.modrinth.game_versions)
        assertEquals(['26.3', '26.3.1', 'Java 25', 'Fabric', 'Environment:Client'], record.curseforge.version_labels)
        assertEquals(record.modrinth.changelog, record.curseforge.changelog)
        assertTrue(record.modrinth.changelog.contains('Minecraft 26.3.1 on Fabric'))
        assertTrue(record.modrinth.changelog.contains('officially supported'))
        writeMetadata(metadata())
        tests.text = JsonOutput.toJson([test + [artifact_sha256: 'b' * 64]])
        fails('different JAR') { Publication.checkedRecord(fixture.file, publication, '26.3-fabric', fixture.root) }
        tests.text = JsonOutput.toJson([test + [minecraft: '26.3']])
        fails('already supported') { metadata() }
        tests.text = JsonOutput.toJson([test + [receipt_sha256: null]])
        fails('Invalid coincidental') { metadata() }
        tests.text = JsonOutput.toJson([test, test])
        fails('Duplicate coincidental') { metadata() }
    }

    @Test
    void storeLabelsRequireCoverageForEveryLoaderOnTheFile() {
        List<Map> games = [[id: '26.1-fabric', minecraft: '26.1', loader: 'fabric'],
                           [id: '26.1.2-quilt', minecraft: '26.1.2', loader: 'quilt', artifactOf: '26.1-fabric']]
        Map artifact = [sha256: 'a' * 64]
        List loaders = ['fabric', 'quilt']
        Map quilt = [minecraft: '26.1.1', loader: 'quilt', sha256: artifact.sha256]
        fails('Missing loader test') {
            CoincidentalCompatibility.versions(games, artifact, loaders, [quilt])
        }
        assertEquals(['26.1', '26.1.2', '26.1.1'],
                CoincidentalCompatibility.versions(games, artifact, loaders, [quilt, quilt + [loader: 'fabric']]))
        List<Map> tests = [quilt + [minecraft: '26.1'], quilt]
        assertTrue(CoincidentalCompatibility.footnote(tests).contains('Minecraft 26.1 and 26.1.1 on Quilt'))
        assertEquals(['26.1', '26.1.2'],
                CoincidentalCompatibility.versions(games, artifact, loaders, [tests[0]]))
    }

    @Test
    void additionalVersionsAreBoundToTheJarBeforeDraftAssembly() {
        File tests = new File(fixture.root, 'runtime-locks/coincidental/1.4.0.json')
        assertTrue(tests.parentFile.mkdirs())
        Map test = [target: fixture.target.id, minecraft: '26.3.1',
                    artifact_sha256: 'c' * 64, receipt_sha256: 'b' * 64]
        tests.text = JsonOutput.toJson([test])
        CandidateManifest candidate = new CandidateManifest(fixture.file)
        fails('different JAR') {
            ReleaseChecks.verifyLibraryDependencies(candidate, 'owner/repo', fixture.root,
                    { throw new AssertionError('An invalid compatibility claim should fail before any download') })
        }
    }

    @Test
    void sharedFootnoteStaysOnTheTestedArtifactAndOnlyAppearsOnce() {
        fixture = SharedPublicationFixture.multiple(new File(directory, 'shared-extra'))
        CandidateManifest manifest = new CandidateManifest(fixture.file)
        File tests = new File(fixture.root, 'runtime-locks/coincidental/' + manifest.identity.version + '.json')
        assertTrue(tests.parentFile.mkdirs())
        Map test = [target: '26.3-fabric', minecraft: '26.3.1', receipt_sha256: 'b' * 64,
                    artifact_sha256: manifest.records['26.3-fabric'].artifact.sha256]
        tests.text = JsonOutput.toJson([test])
        List<Map> reviewed = CoincidentalCompatibility.read(fixture.root, manifest.identity, manifest.specifications.values())
        String text = 'Release notes' + CoincidentalCompatibility.footnote(reviewed) +
                '\n\n<!-- cbbg-candidate-run: 142 -->\n'
        Map value = Publication.metadata(fixture.file, fixture.root, text)
        assertEquals(1, value.records[0].modrinth.changelog.count('Also tested'))
        assertFalse(value.records[1].modrinth.changelog.contains('Also tested'))
        assertFalse(value.records[1].curseforge.version_labels.contains('26.3.1'))
        assertFalse(value.records[0].curseforge.changelog.contains('cbbg-candidate-run'))
    }

    private static String sha512(File file) {
        MessageDigest.getInstance('SHA-512').digest(file.bytes).encodeHex().toString()
    }

    @Test
    void draftOnlyMetadataMayBePlannedButCannotBeUploaded() {
        Map value = metadata()
        value.dry_run_only = true
        writeMetadata(value)
        assertEquals('upload', Publication.plan(fixture.file, publication, '26.3-fabric',
                fixture.root, fetch([], [])).action)
        assertThrows(GradleException) { Publication.requireUploadAllowed(value) }
        value.remove('dry_run_only')
        Publication.requireUploadAllowed(value)
    }

    @Test
    void metadataUsesCheckedCandidateAndExactPublishingLabels() {
        Map result = metadata()
        assertEquals(1, result.schema)
        assertEquals('v1.4.0', result.release)
        assertEquals(CandidateFiles.sha256(fixture.file), result.manifest_sha256)
        assertEquals(1, result.records.size())
        Map record = result.records[0]
        assertEquals(['26.3-fabric'], record.targets)
        assertEquals(fixture.record.artifact, record.artifact)
        assertEquals('UBlXUQbC', record.modrinth.project_id)
        assertEquals('1.4.0+mc26.3-fabric', record.modrinth.version_number)
        assertEquals(['fabric-api'], record.modrinth.required_projects)
        assertEquals('1408371', record.curseforge.project_id)
        assertEquals(['26.3', 'Java 25', 'Fabric', 'Environment:Client'], record.curseforge.version_labels)
        assertEquals('fabric-api:requiredDependency', record.curseforge.relations)
        assertEquals('release', record.modrinth.version_type)
    }
    @Test
    void publishesLegacyFabricWithTheLegacyApiAndPlatformLoaderNames() {
        for (String minecraft : ['1.7.10', '1.12.2']) {
            fixture = CandidateFixture.create(new File(directory, minecraft), true, false,
                    minecraft, null, 'legacy-fabric')
            Map record = metadata().records[0]
            assertEquals([minecraft + '-legacy-fabric'], record.targets)
            assertEquals([minecraft], record.modrinth.game_versions)
            assertEquals(['legacy-fabric'], record.modrinth.loaders)
            assertEquals('1.4.0+mc' + minecraft + '-legacy-fabric', record.modrinth.version_number)
            assertEquals(['legacy-fabric-api'], record.modrinth.required_projects)
            assertEquals([minecraft, 'Java 8', 'Fabric', 'Environment:Client'], record.curseforge.version_labels)
            assertEquals('legacy-fabric-api:requiredDependency', record.curseforge.relations)
        }
    }

    @Test
    void forgePublicationUsesHostProjectNamesAndOnlyTheCheckedLoaders() {
        Map forge = [loader: 'forge', buildProfile: 'forge-legacy', minecraft: '1.7.10',
                     dependencies: [unimixins: '0.3.2', unimixinsMinimum: '0.3.0']]
        Map locks = [forge: [:]]
        assertEquals([loaders: ['forge'], labels: ['Forge'], requiredProjects: ['unimixins'],
                      relations: 'unimixins:requiredDependency'], Publication.installMetadata([forge], locks))

        Map later = forge + [minecraft: '1.12.2', dependencies: [mixinBooter: '11.17']]
        assertEquals([loaders: ['forge'], labels: ['Forge'], requiredProjects: ['mixinbooter'],
                      relations: 'mixin-booter:requiredDependency'], Publication.installMetadata([later], locks))

        Map classic = [loader: 'forge', buildProfile: 'forge-classic', minecraft: '1.20.1']
        assertEquals([loaders: ['forge', 'neoforge'], labels: ['Forge', 'NeoForge'], requiredProjects: [],
                      relations: ''], Publication.installMetadata([classic], locks + ['early-neoforge': [:]]))
        Map modern = [loader: 'forge', buildProfile: 'forge-modern', minecraft: '26.4.1']
        assertEquals([loaders: ['forge'], labels: ['Forge'], requiredProjects: [], relations: ''],
                Publication.installMetadata([modern], null))
    }

    @Test
    void targetReleaseKeepsStableChannelAndArtifactVersion() {
        fixture.manifest.release = 'v1.4.0+mc26.3-fabric'
        fixture.file.text = JsonOutput.toJson(fixture.manifest)
        Map result = metadata()
        assertEquals('v1.4.0+mc26.3-fabric', result.release)
        assertEquals('1.4.0+mc26.3-fabric', result.records[0].modrinth.version_number)
        assertEquals('release', result.records[0].modrinth.version_type)
        assertEquals('release', result.records[0].curseforge.release_type)
        fixture.manifest.release = 'v1.4.0+mc26.3-quilt'
        fixture.file.text = JsonOutput.toJson(fixture.manifest)
        fails('selected artifact owner') { metadata() }
    }

    @Test
    void emptyNotesInvalidProjectsAndBadPackageStopMetadata() {
        fails('Release notes') { Publication.metadata(fixture.file, fixture.root, ' ') }
        File properties = new File(fixture.root, 'gradle.properties')
        properties << 'modrinth_project_id=other\n'
        fails('Invalid publishing project') { metadata() }
        properties.text = properties.text.replace('modrinth_project_id=other\n', '')
        new File(fixture.bundle, fixture.record.artifact.path).bytes = 'changed'.bytes
        assertThrows(GradleException) { metadata() }
    }

    @Test
    void sharedReleaseGeneratesIndependentRecordsWithApplicableNotes() {
        fixture = SharedPublicationFixture.multiple(new File(directory, 'multiple-notes'))
        String notes = '''### Fixed
- Shared fix.
#### Minecraft 26.2, 26.3 — Fabric
- Grouped fix.
#### Minecraft 26.3 — Fabric
- New target fix.
#### Minecraft 26.2 — Fabric
- Older target fix.
#### Fabric
- Common loader fix.
'''
        Map value = Publication.metadata(fixture.file, fixture.root, notes)
        assertEquals(2, value.records.size())
        assertEquals(notes, value.release_notes)
        assertTrue(value.records[0].modrinth.changelog.contains('New target fix.'))
        assertFalse(value.records[0].modrinth.changelog.contains('Older target fix.'))
        assertFalse(value.records[1].curseforge.changelog.contains('New target fix.'))
        assertTrue(value.records[1].curseforge.changelog.contains('Older target fix.'))
        assertTrue(value.records.every { it.modrinth.changelog.contains('Common loader fix.') })
        value.records.eachWithIndex { record, index ->
            List<String> changes = record.modrinth.changelog.readLines().findAll { it.startsWith('- ') }
            assertEquals(['- Shared fix.', '- Grouped fix.',
                          index == 0 ? '- New target fix.' : '- Older target fix.', '- Common loader fix.'], changes)
            assertEquals(record.modrinth.changelog, record.curseforge.changelog)
            assertFalse(record.modrinth.changelog.contains('####'))
        }
        writeMetadata(value)
        assertEquals(['26.2-fabric'], Publication.checkedRecord(fixture.file, publication,
                '26.2-fabric', fixture.root)[1].targets)
        value.records[0].modrinth.changelog = 'tampered other record'
        writeMetadata(value)
        fails('checked candidate') {
            Publication.checkedRecord(fixture.file, publication, '26.2-fabric', fixture.root)
        }
    }

    @Test
    void recordValidationRejectsMissingOrDuplicateOtherTargets() {
        fixture = SharedPublicationFixture.multiple(new File(directory, 'multiple-validation'))
        Map value = metadata()
        value.records.remove(0)
        writeMetadata(value)
        fails('checked candidate') {
            Publication.checkedRecord(fixture.file, publication, '26.2-fabric', fixture.root)
        }
        value = metadata()
        value.records.add(value.records[0])
        writeMetadata(value)
        fails('checked candidate') {
            Publication.checkedRecord(fixture.file, publication, '26.2-fabric', fixture.root)
        }
    }

    @Test
    void sharedArtifactRuntimeAliasesPublishOnceWithStandaloneVersionNotes() {
        fixture = CandidateFixture.create(new File(directory, 'shared-patch'), true, false,
                '26.3', '>=26.3 <26.4')
        fixture.target.compatibleMinecraft = ['26.3.1']
        Map quilt = fixture.target + [id: '26.3-quilt', loader: 'quilt', artifactOf: fixture.target.id]
        quilt.remove('compatibleMinecraft')
        quilt.remove('minecraftDependency')
        Map patch = fixture.target + [id: '26.3.1-fabric', minecraft: '26.3.1', artifactOf: fixture.target.id]
        patch.remove('compatibleMinecraft')
        patch.remove('minecraftDependency')
        fixture.catalog.targets.add(quilt)
        fixture.catalog.targets.add(patch)
        new File(fixture.root, 'targets.json').text = JsonOutput.toJson(fixture.catalog)
        File catalog = new File(fixture.bundle, fixture.record.client_tests.catalog.path)
        catalog.text = JsonOutput.toJson(fixture.catalog)
        fixture.record.client_tests.catalog.sha256 = CandidateFiles.sha256(catalog)
        Map record = CandidateFiles.parse(new StringReader(JsonOutput.toJson(fixture.record))) as Map
        record.id = quilt.id
        fixture.manifest.selected_targets.add(quilt.id)
        fixture.manifest.targets.add(record)
        record = CandidateFiles.parse(new StringReader(JsonOutput.toJson(fixture.record))) as Map
        record.id = patch.id
        fixture.manifest.selected_targets.add(patch.id)
        fixture.manifest.targets.add(record)
        fixture.manifest.catalog_sha256 = CandidateFiles.canonicalHash(fixture.catalog)
        fixture.file.text = JsonOutput.toJson(fixture.manifest)
        Map value = Publication.metadata(fixture.file, fixture.root,
                '''### Fixed
#### Fabric
- Fabric fix.
#### Quilt
- Quilt fix.
#### Minecraft 26.3.1, 26.3.2 — Fabric
- Patch fix.
#### Forge
- Other fix.
''')
        assertEquals(1, value.records.size())
        assertEquals(['26.3-fabric', '26.3-quilt', '26.3.1-fabric'], value.records[0].targets)
        assertEquals(['fabric', 'quilt'], value.records[0].modrinth.loaders)
        assertEquals(['26.3', '26.3.1'], value.records[0].modrinth.game_versions)
        assertEquals(['26.3', '26.3.1', 'Java 25', 'Fabric', 'Quilt', 'Environment:Client'],
                value.records[0].curseforge.version_labels)
        assertTrue(value.records[0].modrinth.changelog.contains('Fabric fix.'))
        assertTrue(value.records[0].modrinth.changelog.contains('Quilt fix.'))
        assertTrue(value.records[0].modrinth.changelog.contains('Patch fix.'))
        assertFalse(value.records[0].modrinth.changelog.contains('Other fix.'))
        assertEquals('''## Minecraft 26.3

### Fixed
#### Minecraft 26.3 — Fabric
- Fabric fix.
#### Minecraft 26.3 — Quilt
- Quilt fix.

## Minecraft 26.3.1

### Fixed
- Fabric fix.
- Patch fix.
''', value.records[0].modrinth.changelog)
        assertEquals(value.records[0].modrinth.changelog, value.records[0].curseforge.changelog)
        writeMetadata(value)
        assertEquals(value.records[0], Publication.checkedRecord(fixture.file, publication,
                fixture.target.id, fixture.root)[1])
        fails('Expected one publishing record') {
            Publication.checkedRecord(fixture.file, publication, quilt.id, fixture.root)
        }
    }

    @Test
    void upstreamArtifactUsesLoaderSuffixWhenCatalogRequiresIt() {
        fixture.target.buildProfile = 'fabric-upstream'
        fixture.target.versionIncludesLoader = true
        new File(fixture.root, 'targets.json').text = JsonOutput.toJson(fixture.catalog)
        File catalog = new File(fixture.bundle, fixture.record.client_tests.catalog.path)
        catalog.text = JsonOutput.toJson(fixture.catalog)
        fixture.record.client_tests.catalog.sha256 = CandidateFiles.sha256(catalog)
        fixture.manifest.catalog_sha256 = CandidateFiles.canonicalHash(fixture.catalog)
        fixture.file.text = JsonOutput.toJson(fixture.manifest)
        Map record = metadata().records[0]
        assertEquals('1.4.0+mc26.3-fabric', record.modrinth.version_number)
        assertEquals('cbbg 1.4.0+mc26.3-fabric', record.curseforge.display_name)
    }

    @Test
    void upstreamArtifactRetainsItsVersionAndUnimplementedTargetsAreRejected() {
        fixture.target.buildProfile = 'fabric-upstream'
        new File(fixture.root, 'targets.json').text = JsonOutput.toJson(fixture.catalog)
        File catalog = new File(fixture.bundle, fixture.record.client_tests.catalog.path)
        catalog.text = JsonOutput.toJson(fixture.catalog)
        fixture.record.client_tests.catalog.sha256 = CandidateFiles.sha256(catalog)
        fixture.manifest.catalog_sha256 = CandidateFiles.canonicalHash(fixture.catalog)
        File artifact = new File(fixture.bundle, fixture.record.artifact.path)
        Map entries = [:]
        new ZipFile(artifact).withCloseable { zip ->
            zip.entries().each { entry ->
                byte[] bytes = zip.getInputStream(entry).bytes
                entries[entry.name] = entry.name == 'fabric.mod.json'
                        ? new String(bytes, 'UTF-8').replace('1.4.0+mc26.3-fabric', '1.4.0+mc26.3').getBytes('UTF-8') : bytes
            }
        }
        CandidateFixture.archive(artifact, entries)
        fixture.record.artifact.sha256 = CandidateFiles.sha256(artifact)
        fixture.file.text = JsonOutput.toJson(fixture.manifest)
        assertEquals('1.4.0+mc26.3', metadata().records[0].modrinth.version_number)
        fixture = CandidateFixture.create(new File(directory, 'unimplemented'), false)
        fails('not implemented') { metadata() }
    }

    @Test
    void checkedRecordRejectsEditsButAcceptsResolvedCurseForgeIds() {
        Map value = metadata()
        value.records[0].curseforge.game_versions = ['1', '2', '3', '4']
        writeMetadata(value)
        List checked = Publication.checkedRecord(fixture.file, publication, '26.3-fabric', fixture.root)
        assertEquals(['1', '2', '3', '4'], checked[1].curseforge.game_versions)
        assertEquals(CandidateFiles.sha256(publication), checked[2])
        value.records[0].curseforge.version_labels << 'Forge'
        writeMetadata(value)
        fails('CurseForge metadata differs') {
            Publication.checkedRecord(fixture.file, publication, '26.3-fabric', fixture.root)
        }
        value = metadata()
        value.records[0].modrinth.loaders << 'quilt'
        writeMetadata(value)
        fails('checked candidate') {
            Publication.checkedRecord(fixture.file, publication, '26.3-fabric', fixture.root)
        }
    }

    @Test
    void destinationLookupSelectsServicesAndRequiresEveryLabel() {
        Map value = metadata()
        Map original = CandidateFiles.parse(new StringReader(JsonOutput.toJson(value))) as Map
        List versions = [[id: 1, name: '26.3', gameVersionTypeID: 10],
                         [id: 2, name: 'Java 25', gameVersionTypeID: 11],
                         [id: 3, name: 'Fabric', gameVersionTypeID: 12],
                         [id: 4, name: 'Client', gameVersionTypeID: 13]]
        List types = [[id: 10, name: 'Minecraft 26.3'], [id: 13, name: 'Environment']]
        List<String> urls = []
        Closure fetch = { String url, Map headers ->
            urls.add(url)
            if (url.endsWith('/game_version')) {
                return [[version: '26.3']]
            }
            if (url.endsWith('/loader')) {
                return [[name: 'fabric']]
            }
            if (url.endsWith('/versions')) {
                return versions
            }
            if (url.endsWith('/version-types')) {
                return types
            }
            throw new AssertionError(url)
        }
        Map resolved = Publication.resolve(value, 'both', fetch, 'fixture')
        assertEquals(['1', '2', '3', '4'], resolved.records[0].curseforge.game_versions)
        assertEquals(original, value)
        assertEquals(4, urls.size())
        urls.clear()
        assertFalse(Publication.resolve(value, 'modrinth', fetch, null).records[0].curseforge
                .containsKey('game_versions'))
        assertEquals(2, urls.size())
        urls.clear()
        assertEquals(['1', '2', '3', '4'],
                Publication.resolve(value, 'curseforge', fetch, 'fixture').records[0].curseforge.game_versions)
        assertEquals(2, urls.size())
        versions.remove(3)
        fails('refusing partial metadata') { Publication.resolve(value, 'curseforge', fetch, 'fixture') }
        fails('Invalid publishing service') { Publication.resolve(value, 'other', fetch, 'fixture') }
    }

    @Test
    void minecraftLabelIsDisambiguatedByVersionType() {
        List versions = [[id: 1, name: '26.3', gameVersionTypeID: 10],
                         [id: 2, name: '26.3', gameVersionTypeID: 20]]
        List types = [[id: 10, slug: 'minecraft-release'], [id: 20, slug: 'modloader']]
        assertEquals(['1'], Publication.curseforgeVersionIds('26.3', ['26.3'], versions, types))
        versions.addAll([[id: 4, name: '26.3.1', gameVersionTypeID: 10],
                         [id: 5, name: '26.3.1', gameVersionTypeID: 20]])
        assertEquals(['1', '4'], Publication.curseforgeVersionIds(
                ['26.3', '26.3.1'], ['26.3', '26.3.1'], versions, types))
        versions << [id: 3, name: '26.3', gameVersionTypeID: 10]
        fails('resolved to 2 entries') {
            Publication.curseforgeVersionIds('26.3', ['26.3'], versions, types)
        }
    }

    @Test
    void minecraftVersionGroupsWorkAcrossHistoricalReleaseLines() {
        for (String mc : ['1.7.10', '1.12.2', '1.20.1', '1.21.1', '26.2']) {
            for (Map group : [[id: 10, name: 'Minecraft ' + mc],
                              [id: 10, name: mc, slug: 'minecraft-' + mc.replace('.', '-')]]) {
                List types = [group, [id: 20, name: 'Forge', slug: 'forge']]
                List versions = [[id: 100, name: mc, gameVersionTypeID: 10],
                                 [id: 101, name: mc, gameVersionTypeID: 1],
                                 [id: 102, name: mc, gameVersionTypeID: 20]]
                assertEquals(['100'], Publication.curseforgeVersionIds(mc, [mc], versions, types))
                versions << [id: 103, name: mc, gameVersionTypeID: 10]
                fails('resolved to 2 entries') {
                    Publication.curseforgeVersionIds(mc, [mc], versions, types)
                }
            }
        }
    }

    @Test
    void curseForgeLookupUsesHeaderAndFailsClosedOnAuthFailure() {
        Map value = metadata()
        List<String> urls = []
        Closure fetch = { String url, Map headers ->
            urls.add(url)
            assertEquals('fixture-token', headers['X-Api-Token'])
            throw new GradleException('HTTP 401')
        }
        fails('HTTP 401') { Publication.resolve(value, 'curseforge', fetch, 'fixture-token') }
        assertEquals(1, urls.size())
        fails('CF_API_TOKEN') { Publication.resolve(value, 'curseforge', fetch, null) }
        assertEquals(1, urls.size())
    }

    private Map existing(Map record) {
        Map upload = record.modrinth
        [id: 'Version1', project_id: upload.project_id, name: upload.version_name,
         version_number: upload.version_number, version_type: upload.version_type,
         status: 'listed', changelog: upload.changelog,
         loaders: ['fabric'], game_versions: ['26.3'],
         dependencies: [[project_id: 'P7dR8mSH', dependency_type: 'required']],
         files: (['artifact', 'sources'] +
                 (record.containsKey('evidence') ? ['evidence'] : [])).collect { String kind ->
             File file = new File(fixture.bundle, record[kind].path)
             [filename: file.name, hashes: [sha512: sha512(file)],
              primary: kind == 'artifact', file_type: kind == 'sources' ? 'sources-jar' : null]
         }]
    }

    private Closure fetch(List versions, List<String> urls) {
        { String url ->
            urls.add(url)
            if (url.endsWith('/version')) {
                return versions
            }
            if (url.endsWith('/fabric-api')) {
                return [id: 'P7dR8mSH']
            }
            return [id: 'UBlXUQbC', slug: 'cbbg']
        }
    }

    @Test
    void preflightChecksAllOwnersAgainstOneFreshProjectAndVersionList() {
        fixture = SharedPublicationFixture.multiple(new File(directory, 'batch'))
        Map value = metadata()
        writeMetadata(value)
        List<String> urls = []
        List plans = Publication.planAll(fixture.bundle, publication, fixture.root, fetch([], urls))
        assertEquals(['26.3-fabric', '26.2-fabric'], plans*.target)
        assertEquals(['upload', 'upload'], plans*.action)
        assertEquals(2, urls.size())
        assertEquals(1, urls.count { it.endsWith('/version') })
        // The next invocation must see a conflict on the second owner.
        Map old = [version_number: value.records[1].modrinth.version_number, name: 'different']
        fails('different metadata') {
            Publication.planAll(fixture.bundle, publication, fixture.root, fetch([old], urls))
        }
        assertEquals(4, urls.size())
        value.records[1].modrinth.version_name = 'tampered'
        writeMetadata(value)
        fails('checked candidate') {
            Publication.planAll(fixture.bundle, publication, fixture.root, fetch([], urls))
        }
        assertEquals(4, urls.size())
    }

    @Test
    void retryReusesExactRemoteVersionAndPlansNewUpload() {
        Map value = metadata()
        writeMetadata(value)
        List<String> urls = []
        Map remote = existing(value.records[0])
        Map result = Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root,
                fetch([remote], urls))
        assertEquals('reuse', result.action)
        assertEquals('Version1', result.version_id)
        assertEquals('https://modrinth.com/mod/cbbg/version/Version1', result.url)
        assertEquals(value.records[0].artifact, result.artifact)
        assertEquals(3, urls.size())
        result = Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root, fetch([], []))
        assertEquals('upload', result.action)
        assertFalse(result.containsKey('version_id'))
    }

    @Test
    void retryReusesPreviousChangelogWithoutAcceptingChangedNotes() {
        String notes = '### Fixed\n\n#### Minecraft 26.3\n\n- Example fix.\n\n<!-- cbbg-candidate-run: 123 -->\n'
        Map value = Publication.metadata(fixture.file, fixture.root, notes)
        writeMetadata(value)
        Map remote = existing(value.records[0])
        remote.changelog = ChangelogNotes.forTargets(notes, [fixture.target])
        assertNotEquals(value.records[0].modrinth.changelog, remote.changelog)
        assertEquals('reuse', Publication.plan(fixture.file, publication, fixture.target.id, fixture.root,
                fetch([remote], [])).action)
        fails('different metadata') {
            Publication.plan(fixture.file, publication, fixture.target.id, fixture.root,
                    { url -> url.endsWith('/version/Version1') ? remote :
                            (url.endsWith('/fabric-api') ? [id: 'P7dR8mSH'] : [id: 'UBlXUQbC', slug: 'cbbg']) },
                    null, 'Version1')
        }
        remote.changelog = remote.changelog.replace('Example fix.', 'Changed fix.')
        fails('different metadata') {
            Publication.plan(fixture.file, publication, fixture.target.id, fixture.root, fetch([remote], []))
        }
    }

    private void checkPreviousAttachments(Map record, List<String> kinds) {
        Map remote = existing(record)
        kinds.each { String kind ->
            File file = new File(fixture.bundle, record[kind].path)
            remote.files.add([filename: file.name, hashes: [sha512: sha512(file)], primary: false,
                              file_type: kind.endsWith('_sources') ? 'sources-jar' : 'other'])
        }
        Map result = Publication.plan(fixture.file, publication, fixture.target.id, fixture.root, fetch([remote], []))
        assertEquals('reuse', result.action)
        assertTrue(kinds.every { !result.containsKey(it) })
        List attachments = remote.files.findAll { item -> kinds.any { item.filename == record[it].path } }
        attachments.each { it.file_type = null }
        assertEquals('reuse', Publication.plan(fixture.file, publication, fixture.target.id,
                fixture.root, fetch([remote], [])).action)
        kinds.each { kind ->
            remote.files.find { it.filename == record[kind].path }.file_type =
                    kind.endsWith('_sources') ? 'sources-jar' : 'other'
        }
        fails('different files') {
            Publication.plan(fixture.file, publication, fixture.target.id, fixture.root,
                    { url -> url.endsWith('/version/Version1') ? remote :
                            (url.endsWith('/fabric-api') ? [id: 'P7dR8mSH'] : [id: 'UBlXUQbC', slug: 'cbbg']) },
                    null, 'Version1')
        }
        Map attachment = remote.files.last()
        String type = attachment.file_type
        attachment.file_type = 'signature'
        fails('differs from candidate') {
            Publication.plan(fixture.file, publication, fixture.target.id, fixture.root, fetch([remote], []))
        }
        attachment.file_type = type
        String hash = attachment.hashes.sha512
        attachment.hashes.sha512 = '0' * 128
        fails('differs from candidate') {
            Publication.plan(fixture.file, publication, fixture.target.id, fixture.root, fetch([remote], []))
        }
        attachment.hashes.sha512 = hash
        String filename = attachment.filename
        attachment.filename = 'unexpected.jar'
        fails('different filenames') {
            Publication.plan(fixture.file, publication, fixture.target.id, fixture.root, fetch([remote], []))
        }
        attachment.filename = filename
        remote.files.remove(attachment)
        fails('different files') {
            Publication.plan(fixture.file, publication, fixture.target.id, fixture.root, fetch([remote], []))
        }
    }

    @Test
    void retryReusesPreviousChangelogAndAttachmentsTogether() {
        CandidateFixture.utilities(fixture)
        String notes = '### Fixed\n\n#### Minecraft 26.3\n\n- Example fix.\n\n<!-- cbbg-candidate-run: 123 -->\n'
        Map value = Publication.metadata(fixture.file, fixture.root, notes)
        writeMetadata(value)
        Map record = value.records[0]
        Map remote = existing(record)
        remote.changelog = ChangelogNotes.forTargets(notes, [fixture.target])
        ['utilities', 'utilities_sources'].each { String kind ->
            File file = new File(fixture.bundle, record[kind].path)
            remote.files.add([filename: file.name, hashes: [sha512: sha512(file)], primary: false,
                              file_type: kind.endsWith('_sources') ? 'sources-jar' : 'other'])
        }
        assertEquals('reuse', Publication.plan(fixture.file, publication, fixture.target.id, fixture.root,
                fetch([remote], [])).action)
        assertEquals('upload', Publication.plan(fixture.file, publication, fixture.target.id, fixture.root,
                fetch([], [])).action)
        assertEquals(['artifact', 'sources'], Publication.uploadKinds(record))
        assertFalse(record.modrinth.changelog.contains('####'))
        assertFalse(record.modrinth.changelog.contains('cbbg-candidate-run'))
    }

    @Test void standaloneLibraryTagsCannotProduceOrUploadPlatformMetadata() {
        Map value = metadata()
        value.release = 'lib/v1.0.0'
        fails("requires 'cbbg'") { Publication.requireUploadAllowed(value) }
        fails("requires 'cbbg'") {
            Publication.resolve(value, 'modrinth', { url -> throw new AssertionError('No platform requests for Lib') })
        }
        fixture.manifest.release = 'lib/v1.0.0'
        fixture.manifest.product = 'lib'
        File contract = new File(fixture.bundle, fixture.record.client_tests.contract.path)
        Map scenario = CandidateFiles.read(contract) as Map
        scenario.product = 'lib'
        contract.text = JsonOutput.toJson(scenario)
        fixture.record.client_tests.contract.sha256 = CandidateFiles.sha256(contract)
        fixture.file.text = JsonOutput.toJson(fixture.manifest)
        fails("requires 'cbbg'") { metadata() }
    }

    @Test void nestedLibraryIsVerifiedWithoutUploadingStandaloneDeveloperFiles() {
        File artifact = new File(fixture.bundle, fixture.record.artifact.path)
        Map entries = [:]
        new ZipFile(artifact).withCloseable { zip ->
            zip.entries().each { entry -> entries[entry.name] = zip.getInputStream(entry).withCloseable { it.readAllBytes() } }
        }
        Map mod = CandidateFiles.parse(new StringReader(new String(entries['fabric.mod.json'], 'UTF-8'))) as Map
        mod.depends.cbbg_lib = '>=1.0.0 <2.0.0'
        entries['fabric.mod.json'] = JsonOutput.toJson(mod).bytes
        CandidateFixture.archive(artifact, entries)
        fixture.record.artifact = CandidateFiles.reference(fixture.bundle, artifact.name)
        ['library': 'cbbg-lib-1.0.0+mc26.3-fabric.jar',
         'library_sources': 'cbbg-lib-1.0.0+mc26.3-fabric-sources.jar'].each { kind, name ->
            File file = new File(fixture.bundle, name)
            CandidateFixture.archive(file, [(kind == 'library' ? 'example/Library.class' : 'example/Library.java'):
                    ('Library attachment ' + kind).bytes])
            fixture.record[kind] = CandidateFiles.reference(fixture.bundle, name)
        }
        String nested = 'META-INF/jars/' + fixture.record.library.path
        mod.jars = [[file: nested]]
        entries['fabric.mod.json'] = JsonOutput.toJson(mod).bytes
        entries[nested] = new File(fixture.bundle, fixture.record.library.path).bytes
        CandidateFixture.archive(artifact, entries)
        fixture.record.artifact = CandidateFiles.reference(fixture.bundle, artifact.name)
        fixture.record.library_release = 'lib/v1.0.0'
        fixture.file.text = JsonOutput.toJson(fixture.manifest)
        Map value = metadata()
        assertEquals(fixture.record.library, value.records[0].library)
        assertEquals(fixture.record.library_sources, value.records[0].library_sources)
        writeMetadata(value)
        Map remote = existing(value.records[0])
        assertEquals(2, remote.files.size())
        Map result = Publication.plan(fixture.file, publication, fixture.target.id, fixture.root, fetch([remote], []))
        assertEquals('reuse', result.action)
        assertFalse(result.containsKey('library'))
        assertFalse(result.containsKey('library_sources'))
        assertEquals(['artifact', 'sources'], Publication.uploadKinds(value.records[0]))
        checkPreviousAttachments(value.records[0], ['library', 'library_sources'])
        value.records[0].library.sha256 = '0' * 64
        writeMetadata(value)
        fails('checked candidate') { Publication.checkedRecord(fixture.file, publication, fixture.target.id, fixture.root) }
    }

    @Test
    void utilityReferencesAreVerifiedWithoutUploadingDeveloperFiles() {
        CandidateFixture.utilities(fixture)
        Map value = metadata()
        assertEquals(fixture.record.utilities, value.records[0].utilities)
        assertEquals(fixture.record.utilities_sources, value.records[0].utilities_sources)
        writeMetadata(value)
        Map remote = existing(value.records[0])
        assertEquals(2, remote.files.size())
        Map result = Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root, fetch([remote], []))
        assertEquals('reuse', result.action)
        assertFalse(result.containsKey('utilities'))
        assertFalse(result.containsKey('utilities_sources'))
        assertEquals(['artifact', 'sources'], Publication.uploadKinds(value.records[0]))
        checkPreviousAttachments(value.records[0], ['utilities', 'utilities_sources'])
        value.records[0].remove('utilities_sources')
        writeMetadata(value)
        fails('checked candidate') {
            Publication.checkedRecord(fixture.file, publication, '26.3-fabric', fixture.root)
        }
    }

    @Test
    void uploadVerificationUsesReturnedVersionIdInsteadOfProjectList() {
        Map value = metadata()
        writeMetadata(value)
        Map remote = existing(value.records[0])
        List<String> urls = []
        Closure lookup = { String url ->
            urls.add(url)
            if (url.endsWith('/version/Version1')) {
                return remote
            }
            if (url.endsWith('/version')) {
                fail('The project list can still omit a new upload')
            }
            if (url.endsWith('/fabric-api')) {
                return [id: 'P7dR8mSH']
            }
            [id: 'UBlXUQbC', slug: 'cbbg']
        }
        Map result = Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root,
                lookup, null, 'Version1')
        assertEquals('reuse', result.action)
        assertEquals('Version1', result.version_id)
        assertTrue(urls.any { it.endsWith('/version/Version1') })
        assertFalse(urls.any { it.endsWith('/project/UBlXUQbC/version') })

        for (Map change : [[id: 'OtherId'], [version_number: 'other']]) {
            Map wrong = new LinkedHashMap(remote) + change
            fails('Unexpected Modrinth upload response') {
                Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root,
                        { String url -> url.endsWith('/version/Version1') ? wrong : lookup(url) }, null, 'Version1')
            }
        }
        String expected = remote.files[0].hashes.sha512
        remote.files[0].hashes.sha512 = '0' * 128
        fails("Modrinth ${value.release} file differs from candidate: ${remote.files[0].filename} " +
                "(SHA-512 expected ${expected}, actual ${'0' * 128})") {
            Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root, lookup, null, 'Version1')
        }
        remote.files[0].hashes.clear()
        fails("SHA-512 expected ${expected}, actual missing or invalid") {
            Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root, lookup, null, 'Version1')
        }
        fails('Invalid Modrinth version ID') {
            Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root, lookup, null, '../other')
        }
    }

    @Test
    void publishesEvidenceAndChecksItWhenRetrying() {
        fixture = CandidateFixture.create(new File(directory, 'with-evidence'), true, true)
        ReleaseEvidence.assemble(new CandidateManifest(fixture.file), fixture.target.id)
        Map value = metadata()
        writeMetadata(value)
        Map record = value.records[0]
        assertTrue(record.evidence.path.endsWith('-evidence.zip'))
        Map remote = existing(record)
        assertEquals(3, remote.files.size())
        remote.files[2].file_type = 'signature'
        Map result = Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root,
                fetch([remote], []))
        assertEquals('reuse', result.action)
        assertEquals(record.evidence, result.evidence)
        remote.files[2].file_type = 'sources-jar'
        fails('file differs') {
            Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root, fetch([remote], []))
        }
        remote.files[2].file_type = null
        assertEquals('reuse', Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root,
                fetch([remote], [])).action)
        Closure uploadedLookup = { String url ->
            url.endsWith('/version/Version1') ? remote : fetch([], []).call(url)
        }
        assertEquals('reuse', Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root,
                uploadedLookup, null, 'Version1').action)
        remote.files[2].file_type = 'signature'
        fails('file differs') {
            Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root,
                    uploadedLookup, null, 'Version1')
        }
        remote.files[2].file_type = null
        remote.files[2].hashes.sha512 = '0' * 128
        fails('file differs') {
            Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root, fetch([remote], []))
        }
        remote.files.remove(2)
        fails('different files') {
            Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root, fetch([remote], []))
        }
        value.records[0].evidence.sha256 = '0' * 64
        writeMetadata(value)
        fails('checked candidate') {
            Publication.checkedRecord(fixture.file, publication, fixture.target.id, fixture.root)
        }
    }

    @Test
    void retryRejectsRemoteConflictsAndLocalEditsBeforeRequests() {
        Map value = metadata()
        writeMetadata(value)
        Map remote = existing(value.records[0])
        for (String field : ['name', 'version_type', 'status', 'changelog', 'project_id']) {
            Map changed = new LinkedHashMap(remote)
            changed[field] = 'other'
            fails('different metadata') {
                Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root, fetch([changed], []))
            }
        }
        Map changed = new LinkedHashMap(remote)
        changed.files = remote.files.collect { new LinkedHashMap(it) }
        changed.files[0].hashes = [sha512: '0' * 128]
        fails('file differs') {
            Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root, fetch([changed], []))
        }
        changed = new LinkedHashMap(remote)
        changed.dependencies = []
        fails('different dependencies') {
            Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root, fetch([changed], []))
        }
        fails('Multiple Modrinth versions') {
            Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root, fetch([remote, remote], []))
        }
        for (List files : [remote.files[0..0], remote.files + [remote.files[0]]]) {
            changed = new LinkedHashMap(remote)
            changed.files = files
            fails('different files') {
                Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root, fetch([changed], []))
            }
        }
        for (Map alteration : [[filename: 'other.jar'], [primary: false], [file_type: 'sources-jar']]) {
            changed = new LinkedHashMap(remote)
            changed.files = remote.files.collect { new LinkedHashMap(it) }
            changed.files[0].putAll(alteration)
            assertThrows(GradleException) {
                Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root, fetch([changed], []))
            }
        }
        value.records[0].modrinth.loaders << 'quilt'
        writeMetadata(value)
        List<String> urls = []
        fails('checked candidate') {
            Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root, fetch([], urls))
        }
        assertEquals([], urls)
    }

    @Test
    void retryNeverTreatsLocalChangesOrReadFailureAsUploadPermission() {
        Map value = metadata()
        writeMetadata(value)
        File artifact = new File(fixture.bundle, value.records[0].artifact.path)
        artifact.bytes = 'changed'.bytes
        assertThrows(GradleException) {
            Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root, fetch([], []))
        }
        // Regenerate the signed references and package for an independent remote-read check.
        fixture = CandidateFixture.create(new File(directory, 'second'))
        value = metadata()
        writeMetadata(value)
        IOException failure = new IOException('request failed')
        IOException observed = assertThrows(IOException) {
            Publication.plan(fixture.file, publication, '26.3-fabric', fixture.root,
                    { String url -> throw failure })
        }
        assertSame(failure, observed)
    }

    @Test
    void legacyRetryPlanUsesAssetsWithoutCandidateManifest() {
        File root = new File(directory, 'legacy-source')
        File assets = new File(directory, 'legacy-assets')
        new File(root, 'src/main/resources').mkdirs()
        assets.mkdirs()
        new File(root, 'gradle.properties').text = '''mod_version=1.4.0
minecraft_version=26.2
archives_base_name=cbbg
modrinth_project_id=UBlXUQbC
curseforge_project_id=1408371
'''
        Map source = [id: 'cbbg', depends: [java: '>=25', fabricloader: '>=0.19.3',
                minecraft: '~${minecraft_version}', 'fabric-api': '*']]
        new File(root, 'src/main/resources/fabric.mod.json').text = JsonOutput.toJson(source)
        Map packaged = [id: 'cbbg', version: '1.4.0+mc26.2', environment: 'client',
                depends: [java: '>=25', fabricloader: '>=0.19.3', minecraft: '~26.2', 'fabric-api': '*']]
        CandidateFixture.archive(new File(assets, 'cbbg-1.4.0+mc26.2.jar'),
                ['fabric.mod.json': JsonOutput.toJson(packaged).bytes,
                 'example/Client.class': [0xca, 0xfe, 0xba, 0xbe, 0, 0, 0, 69] as byte[]])
        CandidateFixture.archive(new File(assets, 'cbbg-1.4.0+mc26.2-sources.jar'),
                ['example/Client.java': 'class Client {}'.bytes])
        Map legacy = LegacyPublication.metadata(root, 'v1.4.0+mc26.2', 'Release notes', false, assets)
        File legacyMetadata = new File(directory, 'legacy-publication.json')
        legacyMetadata.text = JsonOutput.toJson(legacy)
        Map result = Publication.plan(null, legacyMetadata, '26.2-fabric', root,
                fetch([], []), assets)
        assertEquals('upload', result.action)
        assertEquals('1.4.0+mc26.2', result.version_number)
        assertFalse(result.containsKey('manifest_sha256'))
        assertEquals([result], Publication.planAll(assets, legacyMetadata, root, fetch([], [])))
        fails('selected target') {
            Publication.plan(null, legacyMetadata, 'wrong', root, fetch([], []), assets)
        }
    }
}
