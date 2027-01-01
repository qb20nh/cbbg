package cbbg.gradle

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.*

class TargetCatalogTest {
    private static final File CATALOG = new File('../targets.json')

    private static Map copyData() {
        (Map) new JsonSlurper().parseText(JsonOutput.toJson(TargetCatalog.read(CATALOG).data))
    }

    private static Map target(Map data, String id) {
        (Map) data.targets.find { it.id == id }
    }

    private static TargetCatalog withPendingTarget() {
        Map data = copyData()
        target(data, '26.4.1-fabric').implemented = false
        target(data, '26.4-fabric').implemented = false
        new TargetCatalog(data)
    }

    private static void rejects(Map data, String message) {
        IllegalArgumentException error = assertThrows(IllegalArgumentException) {
            new TargetCatalog(data)
        }
        assertTrue(error.message.toLowerCase().contains(message.toLowerCase()), error.message)
    }

    @Test
    void onlyClassicFabricBuildsMaySelectAnApiId() {
        Map data = copyData()
        target(data, '1.18.2-fabric').fabricApiId = 'fabricloader'
        rejects(data, 'Fabric API ID')

        data = copyData()
        target(data, '1.21.1-fabric').fabricApiId = 'fabric'
        rejects(data, 'Fabric API ID')
    }

    @Test
    void actualCatalogSelectsRuntimeTargetsAndArtifactOwners() {
        TargetCatalog catalog = TargetCatalog.read(CATALOG)
        Map data = copyData()
        List<Map> defaults = data.targets.findAll { it.id in data.ciTargets }
        List<Map> pending = defaults.findAll { !it.implemented }
        List<String> implemented = data.targets.findAll { it.implemented }*.id
        assertEquals(data.targets*.id, catalog.select()*.id)
        assertEquals(defaults*.id, catalog.defaults()*.id)
        assertEquals(implemented, catalog.select().findAll { it.implemented }*.id)
        if (pending) {
            assertTrue(assertThrows(IllegalArgumentException) { catalog.defaults(true) }
                    .message.contains('Targets not implemented: ' + pending*.id.join(', ')))
        } else {
            assertEquals(defaults*.id, catalog.defaults(true)*.id)
        }
        List<String> owners = data.targets.findAll { it.implemented }.collect { it.artifactOf ?: it.id }.unique()
        assertEquals(owners, catalog.matrix(implemented.join(','), true)*.id)
        assertEquals(['26.3-fabric'], catalog.matrix('26.3-fabric', true)*.id)
        assertEquals(['26.3-neoforge'], catalog.artifacts('26.3-neoforge')*.id)
        assertEquals(['1.21.1-neoforge', '1.21.11-neoforge', '26.1.2-neoforge', '26.2-neoforge', '26.3-neoforge',
                      '26.4-neoforge', '26.4.1-neoforge'],
                catalog.selectProfile('neoforge-modern')*.id)
        assertEquals(['26.3-fabric', '26.3-quilt'], catalog.select('26.3-quilt,26.3-fabric')*.id)
        assertEquals(['26.3-fabric'], catalog.artifacts('26.3-quilt,26.3-fabric')*.id)
        assertEquals([[
                id: '26.3-fabric', minecraft: '26.3', loader: 'fabric', java: 25,
                renderer: 'renderpearl', buildProfile: 'fabric-modern',
                runtimeTargets: ['26.3-fabric', '26.3-quilt']
        ]], catalog.matrix('26.3-quilt,26.3-fabric'))
        assertEquals(['26.3-quilt'], catalog.matrix('26.3-quilt')[0].runtimeTargets)
        assertEquals(['26.1-fabric'], catalog.artifacts('26.1.2-fabric,26.1.1-fabric,26.1-fabric')*.id)
        assertEquals(['26.1-fabric', '26.1.1-fabric', '26.1.2-fabric'],
                catalog.matrix('26.1.2-fabric,26.1.1-fabric,26.1-fabric')[0].runtimeTargets)
        assertEquals(['26.1-fabric'], catalog.artifacts('26.1.2-quilt')*.id)
        def shared = ['26.1-fabric', '26.1.1-fabric', '26.1.2-fabric', '26.1.2-quilt']
        assertEquals(shared as Set, catalog.releaseTargets(shared).keySet())
        shared.each { omitted ->
            assertThrows(IllegalArgumentException) {
                catalog.releaseTargets(shared - omitted)
            }
        }
    }

    @Test
    void shaderImportsFollowTheMinecraftRenderer() {
        TargetCatalog catalog = TargetCatalog.read(CATALOG)
        ['1.21.1-fabric', '1.21.11-fabric', '26.1-fabric', '26.1.1-fabric',
         '26.1.2-fabric', '26.2-fabric'].each { id ->
            assertEquals('#moj_import', TargetCatalog.shaderImport(catalog.select(id)[0]))
        }
        assertEquals('#include', TargetCatalog.shaderImport(catalog.select('26.3-fabric')[0]))
    }

    @Test
    void olderFabricTargetDeclaresItsSeparateClientTestModule() {
        Map entry = target(copyData(), '1.21.1-fabric')
        assertEquals(21, entry.java)
        assertEquals('gl3', entry.renderer)
        assertTrue(entry.implemented)
        assertEquals('0.16.0', entry.dependencies.minimumLoader)
        assertEquals('0.101.2+1.21.1', entry.dependencies.minimumFabricApi)
        assertEquals('2.0.0+99ff640a04', entry.dependencies.clientGametest)
        assertEquals(['opengl'], entry.backends)
        Map stableIris = TargetCatalog.effectiveDependencies(entry, 'iris')
        assertEquals('zsoi0dso', stableIris.iris)
        assertEquals('u1OEbNKx', stableIris.sodium)
        assertEquals('SMxNOGZ6', TargetCatalog.effectiveDependencies(entry, 'sodium').sodium)
        assertTrue(entry.compatibilityProfiles.containsKey(
                'modmenu+sodium+iris+renderscale+chatpatches+immediatelyfast'))
    }

    @Test
    void classicVulkanModIsLimitedToItsPinnedCompatibilityProfile() {
        Map data = copyData()
        Map entry = target(data, '1.20.1-fabric')
        assertEquals(['opengl'], entry.backends)
        assertEquals(['opengl'], entry.compatibilityProfiles.none)
        assertEquals(['vulkan'], entry.compatibilityProfiles.vulkanmod)
        new TargetCatalog(data)

        entry.compatibilityProfiles.none << 'vulkan'
        rejects(data, 'compatibility backends')
        data = copyData()
        target(data, '1.20.1-fabric').dependencies.remove('vulkanModSha512')
        rejects(data, 'pinned classic Fabric adapter')
        data = copyData()
        target(data, '1.20.1-fabric').compatibilityProfiles.vulkanmod = ['opengl']
        rejects(data, 'compatibility backends')
    }

    @Test
    void selectionsRejectUnknownDuplicatesAndPendingTargets() {
        TargetCatalog catalog = TargetCatalog.read(CATALOG)
        for (String selection : ['', '26.3-fabric,', '26.3-fabric,26.3-fabric']) {
            assertThrows(IllegalArgumentException) { catalog.select(selection) }
        }
        assertTrue(assertThrows(IllegalArgumentException) { catalog.select('unknown') }
                .message.contains('Unknown targets'))
        assertTrue(assertThrows(IllegalArgumentException) { withPendingTarget().matrix('26.4-fabric', true) }
                .message.contains('not implemented'))
        Map pending = copyData()
        target(pending, '26.3-fabric').implemented = false
        rejects(pending, 'Shared artifact owner is not implemented: 26.3-quilt')
        target(pending, '26.3-quilt').implemented = false
        TargetCatalog pendingCatalog = new TargetCatalog(pending)
        assertTrue(assertThrows(IllegalArgumentException) { pendingCatalog.defaults(true) }
                .message.startsWith('Targets not implemented: 26.3-fabric'))
        assertThrows(IllegalArgumentException) { catalog.selectProfile('missing') }
    }

    @Test
    void schemaAndTargetFieldsAreValidated() {
        Map data = copyData()
        data.schema = 2
        rejects(data, 'schema')
        data = copyData()
        data.targets << data.targets[0]
        rejects(data, 'Duplicate target')
        data = copyData()
        target(data, '26.3-fabric').backends << 'metal'
        rejects(data, 'backends')
        data = copyData()
        target(data, '1.20.1-fabric').projectionApi = null
        rejects(data, 'projection API')
        data = copyData()
        target(data, '1.19.2-fabric').sourceGroups = []
        rejects(data, 'source groups')
        data = copyData()
        target(data, '26.2-fabric').versionIncludesLoader = 'true'
        rejects(data, 'version format')
    }

    @Test void selectionErrorsListValidTargetsAndRequiredAliases() {
        TargetCatalog catalog = TargetCatalog.read(CATALOG)
        String unknown = assertThrows(IllegalArgumentException) { catalog.select('26.3') }.message
        assertTrue(unknown.contains('26.3-fabric'), unknown)
        assertTrue(unknown.contains('targets.json'), unknown)
        String pending = assertThrows(IllegalArgumentException) { withPendingTarget().select('26.4-fabric', true) }.message
        assertTrue(pending.contains('26.3-fabric'), pending)
        assertTrue(pending.contains('Implemented targets'), pending)
        String missing = assertThrows(IllegalArgumentException) {
            catalog.releaseTargets(['26.1-fabric'])
        }.message
        assertTrue(missing.contains('-Ptargets='), missing)
        assertTrue(missing.contains('26.1.1-fabric'), missing)
    }

    @Test
    void compatibilityAndSharedArtifactRulesAreValidated() {
        for (Object profiles : [[:], [none: ['opengl']],
                [none: ['opengl', 'vulkan'], iris: ['metal']],
                [none: ['opengl', 'vulkan'], iris: ['opengl', 'opengl']]]) {
            Map data = copyData()
            target(data, '26.3-fabric').compatibilityProfiles = profiles
            rejects(data, (profiles == [:] || profiles == [none: ['opengl']]) ?
                    'base fixture' : 'compatibility')
        }
        Map data = copyData()
        target(data, '1.20.1-quilt').java = 8
        rejects(data, 'shared artifact')
        data = copyData()
        target(data, '1.20.1-quilt').java = 21
        assertEquals(['1.20.1-fabric'], new TargetCatalog(data).artifacts('1.20.1-quilt')*.id)
        data = copyData()
        target(data, '1.20.1-quilt').artifactOf = '26.3-fabric'
        rejects(data, 'shared artifact')
        data = copyData()
        target(data, '26.1-fabric').compatibleMinecraft = ['26.1.1']
        rejects(data, 'shared artifact')
        data = copyData()
        target(data, '26.1.1-fabric').java = 21
        rejects(data, 'shared artifact')
        data = copyData()
        target(data, '26.1.2-fabric').artifactOf = '26.1.1-fabric'
        rejects(data, 'shared artifact')
        data = copyData()
        target(data, '26.1-fabric').compatibleMinecraft = ['26.2']
        rejects(data, 'compatible Minecraft')
        data = copyData()
        target(data, '26.1-fabric').minecraftDependency = '>=26.1 <26.3'
        rejects(data, 'compatible Minecraft')
    }

    @Test
    void renderPearlPatchesUseTheSubpassPipelineAndOneReleaseArtifact() {
        TargetCatalog catalog = TargetCatalog.read(CATALOG)
        List<String> runtimes = ['26.4-fabric', '26.4.1-fabric']
        assertTrue(TargetCatalog.usesRenderSubpasses([renderer: 'renderpearl', minecraft: '26.4.1']))
        assertFalse(TargetCatalog.usesRenderSubpasses([renderer: 'renderpearl', minecraft: '26.40']))
        assertEquals(['26.4-fabric'], catalog.artifacts(runtimes.join(','))*.id)
        assertEquals(runtimes, catalog.matrix(runtimes.join(','))[0].runtimeTargets)
        assertEquals(runtimes as Set, catalog.releaseTargets(runtimes).keySet())
        runtimes.each { omitted ->
            assertThrows(IllegalArgumentException) {
                catalog.releaseTargets(runtimes - omitted)
            }
        }
    }

    @Test
    void forgePatchPairsShareOnlyWithinEachLoader() {
        TargetCatalog catalog = TargetCatalog.read(CATALOG)
        for (String loader : ['forge', 'neoforge']) {
            List<String> pair = ['26.4-' + loader, '26.4.1-' + loader]
            List<Map> runtimes = catalog.select(pair.join(','))
            Map owner = runtimes.first()
            assertEquals([pair.first()], catalog.artifacts(pair.join(','))*.id)
            assertEquals('[26.4],[26.4.1]', '[' + PackageChecks.forgeMinecraftVersions(owner) + ']')
            Map install = Publication.installMetadata(runtimes, [:])
            assertEquals([loader], install.loaders)
            assertEquals([loader == 'forge' ? 'Forge' : 'NeoForge'], install.labels)
            assertEquals(['26.4', '26.4.1'], CoincidentalCompatibility.versions(runtimes, [:], install.loaders, []))
            assertEquals(pair, catalog.matrix(pair.join(',')).first().runtimeTargets)
            assertEquals(pair as Set, catalog.releaseTargets(pair).keySet())
            pair.each { omitted ->
                assertThrows(IllegalArgumentException) { catalog.releaseTargets(pair - omitted) }
            }
        }
        Map data = copyData()
        target(data, '26.4.1-forge').artifactOf = '26.4-neoforge'
        rejects(data, 'shared patch runtime')
        data = copyData()
        target(data, '26.4.1-neoforge').implemented = false
        rejects(data, 'shared patch runtime')
    }

    @Test
    void forgePatchUsesTheExistingAdaptersButPinsItsOwnLoaderAndGame() {
        Map data = copyData()
        Map forge = target(data, '26.4.1-forge')
        assertEquals('26.4', PackageChecks.forgeAdapter(forge))
        assertEquals('26.3', PackageChecks.forgeAdapter(target(data, '26.3-forge')))
        assertEquals('67', PackageChecks.forgeMetadataValues(target(data, '26.4-forge'), '1.5.1').loader_major)
        assertEquals([version: '1.5.1', loader_major: '68', forge_version: '68.0.0', minecraft_version: '26.4.1'],
                PackageChecks.forgeMetadataValues(forge, '1.5.1'))

        Map fabric = target(data, '26.4.1-fabric')
        Map neo = target(data, '26.4.1-neoforge')
        Map layout = NeoForgeSources.layout(neo, fabric, target(data, fabric.artifactOf))
        assertTrue(layout.main.java*.path.contains('adapters/neoforge/26.4/src/main/java'))
        assertFalse(layout.main.java*.path.contains('adapters/neoforge/26.4.1/src/main/java'))
    }

    @Test
    void neoForgePermitsLoaderUpdatesForTheSameGameAndLibrary() {
        copyData().targets.findAll { it.buildProfile == 'neoforge-modern' }.each { neo ->
            String adapter = NeoForgeSources.adapterRoot(neo)
            String metadata = new File("../${adapter}/main/resources/META-INF/neoforge.mods.toml").text.normalize()
            assertTrue(metadata.contains('versionRange = "[${neoforge},)"'), neo.id)
            assertTrue(metadata.contains('versionRange = "[${minecraft}]"'), neo.id)
            assertTrue(metadata.contains('versionRange = "[${libraryVersion}]"'), neo.id)
        }
    }

    @Test
    void neoForgeRegistersTheSharedSodiumSettingsPage() {
        Map data = copyData()
        String entry = 'com.qb20nh.cbbg.compat.sodium.CbbgSodiumConfig'
        String source = 'adapters/fabric/shared/src/main/java/' + entry.replace('.', '/') + '.java'
        data.targets.findAll { it.buildProfile == 'neoforge-modern' }.each { neo ->
            Map fabric = target(data, neo.minecraft + '-fabric')
            Map layout = NeoForgeSources.layout(neo, fabric, target(data, fabric.artifactOf ?: fabric.id))
            assertEquals(1, layout.main.java.count { FabricSources.contains(it, source) }, neo.id)
            String adapter = NeoForgeSources.adapterRoot(neo)
            String metadata = new File("../${adapter}/main/resources/META-INF/neoforge.mods.toml").text.normalize()
            assertTrue(metadata.contains('[modproperties.cbbg]\n"sodium:config_api_user" = "' + entry + '"'), neo.id)
        }
    }

    @Test
    void minecraftPatchRangeDoesNotDeclareSharedArtifacts() {
        Map data = copyData()
        Map fabric = target(data, '26.2-fabric')
        fabric.minecraftDependency = '~26.2'
        assertEquals(['26.2-fabric'], new TargetCatalog(data).artifacts('26.2-fabric')*.id)
        for (String dependency : ['~26.3', '*', '>=26.2']) {
            fabric.minecraftDependency = dependency
            rejects(data, 'Minecraft dependency')
        }
        data = copyData()
        target(data, '26.2-quilt').minecraftDependency = '~26.2'
        rejects(data, 'Minecraft dependency')
    }

    @Test
    void fabricPreviewUsesAnExactNormalizedDependency() {
        [
                '26.4-snapshot-10': '26.4-alpha.10',
                '26.4-pre-2': '26.4-pre.2'
        ].each { minecraft, dependency ->
            Map data = copyData()
            data.targets.removeAll { it.artifactOf == '26.4-fabric' }
            Map preview = target(data, '26.4-fabric')
            preview.remove('compatibleMinecraft')
            preview.implemented = false
            preview.minecraft = minecraft
            preview.id = minecraft + '-fabric'
            preview.minecraftDependency = dependency
            assertEquals(dependency,
                    new TargetCatalog(data).select(preview.id as String).first().minecraftDependency)
            preview.minecraftDependency = minecraft
            rejects(data, 'Minecraft dependency')
            preview.minecraftDependency = dependency
            preview.implemented = true
            rejects(data, 'Minecraft dependency')
        }
    }

    @Test
    void compatibilityDependencyOverridesAreValidatedAndSelected() {
        Map data = copyData()
        Map fabric = target(data, '26.2-fabric')
        assertEquals('xJZxADzI', TargetCatalog.effectiveDependencies(fabric, 'iris').sodium)
        assertEquals('2Yom1N68', TargetCatalog.effectiveDependencies(fabric, 'sulkan').sodium)
        assertEquals('2Yom1N68', TargetCatalog.effectiveDependencies(fabric,
                'modmenu+sodium+sulkan+renderscale+chatpatches+immediatelyfast').sodium)
        assertEquals('xJZxADzI', fabric.dependencies.sodium)
        for (Object overrides : [[:], [], [unknown: [sodium: 'pin']], [sulkan: [:]],
                [sulkan: []],
                [sulkan: [loader: 'pin']], [sulkan: [fabricApi: 'pin']],
                [sulkan: [minimumLoader: 'pin']], [sulkan: [fabricApiUpperExclusive: 'pin']],
                [sulkan: [missing: 'pin']], [sulkan: [sodium: '']],
                [sulkan: [sodium: '  ']], [sulkan: [sodium: 3]]]) {
            data = copyData()
            target(data, '26.2-fabric').compatibilityDependencyOverrides = overrides
            rejects(data, 'compatibility dependency overrides')
        }
    }

    @Test
    void glChangerProfilesHaveDependenciesForBothMinecraft121Targets() {
        Map data = copyData()
        for (String id : ['1.21.1-fabric', '1.21.11-fabric']) {
            Map fabric = target(data, id)
            String forceProfile = id == '1.21.1-fabric' ? 'forcegl2' : 'forcegl2+yacl'
            assertEquals(['opengl'], fabric.compatibilityProfiles[forceProfile])
            assertEquals(['opengl'], fabric.compatibilityProfiles.threatengl)
            assertEquals(id == '1.21.1-fabric' ? 'x831iJzz' : 'PK6vSUU6',
                    TargetCatalog.effectiveDependencies(fabric, forceProfile).forceGl2)
            assertEquals('nK30v84J', TargetCatalog.effectiveDependencies(fabric, 'threatengl').threatenGl)
        }
        new TargetCatalog(data)
    }

    @Test
    void ciTargetsAndPathsAreValidated() {
        for (Object defaults : [[], ['unknown'], ['26.3-fabric', '26.3-fabric'], [false], '26.3-fabric']) {
            Map data = copyData()
            data.ciTargets = defaults
            rejects(data, 'CI targets')
        }
        Map data = copyData()
        data.remove('ciTargets')
        assertTrue(assertThrows(IllegalArgumentException) { new TargetCatalog(data).defaults() }
                .message.contains('No CI targets'))
        for (String profile : ['../outside', '/outside', 'a/b', 'C:\\outside']) {
            data = copyData()
            target(data, '26.3-fabric').buildProfile = profile
            rejects(data, 'build profile')
        }
        for (String source : ['../../outside', '/outside', 'C:\\outside', 'a\\..\\outside']) {
            data = copyData()
            target(data, '1.19.2-fabric').sourceGroups = [source]
            rejects(data, 'source groups')
        }
    }
}
