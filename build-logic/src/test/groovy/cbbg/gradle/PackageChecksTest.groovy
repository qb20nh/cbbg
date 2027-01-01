package cbbg.gradle

import groovy.json.JsonOutput
import org.gradle.api.GradleException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

import static org.junit.jupiter.api.Assertions.*

class PackageChecksTest {
    @TempDir File root

    private static byte[] header(int major, int minor = 0) {
        ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putInt((int) 0xCAFEBABE).putShort((short) minor)
                .putShort((short) major).array()
    }

    private static void archive(File file, Map<String, byte[]> entries) {
        new ZipOutputStream(file.newOutputStream()).withCloseable { ZipOutputStream zip ->
            entries.each { String name, byte[] bytes ->
                zip.putNextEntry(new ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    private static byte[] json(Object value) { JsonOutput.toJson(value).getBytes('UTF-8') }
    private static String hash(byte[] bytes) { MessageDigest.getInstance('SHA-256').digest(bytes).encodeHex().toString() }
    private static Map reference(File file) { [path: file.name, sha256: hash(file.bytes)] }

    private static void fails(String message, Closure operation) {
        GradleException error = assertThrows(GradleException) { operation.call() }
        assertTrue(error.message.contains(message), error.message)
    }

    @Test void forgePackageChecksProcessedResourcesMixinClassesAndJarJarDependency() {
        File packaged = new File(root, 'forge.jar')
        File processed = new File(root, 'resources')
        File dependency = new File(root, 'mixinextras-forge-0.5.3.jar')
        archive(dependency, ['example/Extra.class': header(52)])
        String nested = 'META-INF/jarjar/' + dependency.name
        String locale = 'assets/cbbg/lang/en_us.json'
        Map resources = ['META-INF/mods.toml': 'modLoader="javafml"'.bytes,
                         (locale): json([title: 'CBBG']),
                         'cbbg.mixins.json': json([required: true, compatibilityLevel: 'JAVA_17',
                                 package: 'example.mixin', client: ['Renderer'], refmap: 'cbbg.refmap.json'])]
        resources.each { name, contents ->
            File file = new File(processed, name)
            file.parentFile.mkdirs()
            file.bytes = contents
        }
        Map metadata = [jars: [[identifier: [group: 'io.github.llamalad7', artifact: 'mixinextras-forge'],
                                version: [range: '[0.5.3,)', artifactVersion: '0.5.3'],
                                path: nested, isObfuscated: false]]]
        Map entries = resources + ['META-INF/MANIFEST.MF': 'Manifest-Version: 1.0\nMixinConfigs: cbbg.mixins.json\n\n'.bytes,
                                   'example/mixin/Renderer.class': header(61),
                                   'cbbg.refmap.json': json([mappings: [:]]),
                                   'META-INF/jarjar/metadata.json': json(metadata), (nested): dependency.bytes]
        def verify = { PackageChecks.verifyForgeMetadata(packaged, processed, 17, dependency, '0.5.3') }
        archive(packaged, entries)
        verify()
        archive(packaged, entries + [(locale): json([title: 'Different'])])
        fails('differs from processed output') { verify() }
        archive(packaged, entries.findAll { it.key != 'example/mixin/Renderer.class' })
        fails('Missing declared class') { verify() }
        archive(packaged, entries.findAll { it.key != 'cbbg.refmap.json' })
        fails('Missing or invalid resource') { verify() }
        archive(packaged, entries + [(nested): 'Changed dependency'.bytes])
        fails('differs from the resolved dependency') { verify() }
        archive(packaged, entries + ['META-INF/jarjar/extra.jar': dependency.bytes])
        fails('Unexpected Forge nested JARs') { verify() }
    }

    @Test void forge12111UsesOnlyTheTextureFormatMixin() {
        Map target = [minecraft: '1.21.11', renderer: 'blaze-texture-format', buildProfile: 'forge-modern']
        assertEquals('cbbg.blaze-texture-format.mixins.json', PackageChecks.forgeMixinConfig(target))
    }

    @ParameterizedTest
    @ValueSource(strings = ['gl3', 'blaze-texture-format', 'blaze-gpu-format', 'renderpearl'])
    void modernForgeChecksTheRendererMixinConfig(String renderer) {
        String expected = renderer == 'renderpearl' ? 'cbbg.renderpearl.mixins.json' : 'cbbg.mixins.json'
        if (renderer == 'blaze-texture-format') {
            expected = 'cbbg.blaze-texture-format.mixins.json,cbbg.world-clear.mixins.json'
        }
        if (renderer == 'gl3') expected = 'cbbg.gl3.mixins.json,cbbg_lib.gl3.mixins.json'
        Map target = [renderer: renderer, buildProfile: 'forge-modern']
        assertEquals(expected, PackageChecks.forgeMixinConfig(target))
        File packaged = new File(root, 'modern-forge.jar')
        File processed = new File(root, 'resources')
        File dependency = new File(root, 'mixinextras-forge-0.5.3.jar')
        archive(dependency, ['example/Extra.class': header(52)])
        String nested = 'META-INF/jarjar/' + dependency.name
        Map resources = ['META-INF/mods.toml': 'modLoader="javafml"'.bytes,
                         'META-INF/accesstransformer.cfg': 'public example.Target'.bytes]
        Map mixinClasses = [:]
        expected.tokenize(',').eachWithIndex { name, index ->
            String mixinClass = "Renderer${index}"
            resources[name] = json([required: true, compatibilityLevel: 'JAVA_21',
                                    package: 'example.mixin', client: [mixinClass]])
            mixinClasses["example/mixin/${mixinClass}.class".toString()] = header(69)
        }
        resources.each { name, contents ->
            File file = new File(processed, name)
            file.parentFile.mkdirs()
            file.bytes = contents
        }
        Map metadata = [jars: [[identifier: [group: 'io.github.llamalad7', artifact: 'mixinextras-forge'],
                                version: [range: '[0.5.3,)', artifactVersion: '0.5.3'],
                                path: nested, isObfuscated: false]]]
        def manifest = { config ->
            "Manifest-Version: 1.0\nAutomatic-Module-Name: cbbg\nMixinConfigs: ${config}\n\n".bytes
        }
        Map entries = resources + mixinClasses + ['META-INF/MANIFEST.MF': manifest(expected),
                                   'com/qb20nh/cbbg/CbbgForge.class': header(69),
                                   'META-INF/jarjar/metadata.json': json(metadata), (nested): dependency.bytes]
        def verify = { PackageChecks.verifyForgeMetadata(packaged, processed, 25, dependency, '0.5.3',
                true, PackageChecks.forgeMixinConfig(target)) }
        archive(packaged, entries)
        verify()
        String wrong = expected.contains(',') ? expected.tokenize(',').first() :
                (expected == 'cbbg.mixins.json' ? 'cbbg.renderpearl.mixins.json' : 'cbbg.mixins.json')
        archive(packaged, entries + ['META-INF/MANIFEST.MF': manifest(wrong)])
        fails('Unexpected Forge MixinConfigs') { verify() }
        if (expected.contains(',')) {
            archive(packaged, entries.findAll { it.key != 'example/mixin/Renderer1.class' })
            fails('Missing declared class: example.mixin.Renderer1') { verify() }
        }
    }

    @Test void nestedLibraryMatchesStandaloneAndRejectsDuplicateClasses() {
        File library = new File(root, 'cbbg-lib-1.0.0+mc26.3-fabric.jar')
        String api = 'com/qb20nh/cbbg/api/NoiseVolume.class'
        archive(library, [(api): header(52)])
        File main = new File(root, 'cbbg.jar')
        String path = 'META-INF/jars/' + library.name
        Map entries = ['fabric.mod.json': json([jars: [[file: path]]]),
                       (path): library.bytes, 'com/qb20nh/cbbg/Cbbg.class': header(69)]
        archive(main, entries)
        PackageChecks.verifyNestedLibrary(main, library)
        archive(main, entries + ['META-INF/jars/cbbg-lib-0.9.0+mc26.3-fabric.jar': library.bytes])
        fails('Unexpected nested CBBG Lib') { PackageChecks.verifyNestedLibrary(main, library) }
        archive(main, entries + [(api): header(52)])
        fails('duplicate classes') { PackageChecks.verifyNestedLibrary(main, library) }
        archive(library, [(api): header(53)])
        archive(main, entries)
        fails('differs from the standalone') { PackageChecks.verifyNestedLibrary(main, library) }
    }

    @Test void libraryMetadataRequiresPublicApisAndRejectsMainEntrypoints() {
        Map target = [loader: 'fabric', minecraft: '26.3', java: 25, dependencies: [loader: '0.19.5']]
        Map metadata = [schemaVersion: 1, id: 'cbbg_lib', version: '1.0.0+mc26.3-fabric', environment: 'client',
                        depends: [fabricloader: '>=0.19.5', minecraft: '26.3', java: '>=25']]
        Map entries = ['fabric.mod.json': json(metadata)]
        ['com/qb20nh/cbbg/api/Dithering.class', 'com/qb20nh/cbbg/api/DitherOptions.class',
         'com/qb20nh/cbbg/api/NoiseVolume.class', 'com/qb20nh/cbbg/render/DitherPass.class'].each {
            entries[it] = header(69)
        }
        ['assets/cbbg/shaders/core/cbbg_dither.fsh', 'assets/cbbg/shaders/core/cbbg_demo.fsh',
         'assets/cbbg/shaders/include/dither.glsl'].each { entries[it] = 'shader'.bytes }
        File artifact = new File(root, 'library.jar')
        archive(artifact, entries)
        PackageChecks.verifyFabricMetadata(artifact, target, metadata.version, 'lib')
        metadata.entrypoints = [client: ['example.Client']]
        entries['fabric.mod.json'] = json(metadata)
        archive(artifact, entries)
        fails('client entrypoints') { PackageChecks.verifyFabricMetadata(artifact, target, metadata.version, 'lib') }
        metadata.remove('entrypoints')
        entries['fabric.mod.json'] = json(metadata)
        entries.remove('com/qb20nh/cbbg/render/DitherPass.class')
        archive(artifact, entries)
        fails('public API') { PackageChecks.verifyFabricMetadata(artifact, target, metadata.version, 'lib') }
    }

    @ParameterizedTest
    @ValueSource(strings = ['1.16.5', '1.18.2', '1.19.2', '1.20.1'])
    void classicFabricRequiresTheApiIdSharedByItsReleases(String minecraft) {
        Map s = specimen()
        int java = minecraft == '1.16.5' ? 8 : 17
        Map target = TargetCatalog.read(new File('../targets.json')).select(minecraft + '-fabric').first()
        s.target.minecraft = minecraft
        s.target.fabricApiId = target.fabricApiId
        s.target.java = java
        s.metadata.depends.minecraft = minecraft
        s.metadata.depends.java = '>=' + java
        s.binary['cbbg.mixins.json'] = json(s.mixin + [compatibilityLevel: 'JAVA_' + java])
        String required = minecraft == '1.20.1' ? 'fabric-api' : 'fabric'
        String other = required == 'fabric' ? 'fabric-api' : 'fabric'
        s.metadata.depends.remove('fabric-api')
        s.metadata.depends[other] = '*'
        s.binary['fabric.mod.json'] = json(s.metadata)
        archive(s.artifact, s.binary)
        Map earlier = new LinkedHashMap(s.target)
        earlier.remove('fabricApiId')
        if (minecraft in ['1.18.2', '1.19.2']) {
            PackageChecks.verifyFabricMetadata(s.artifact, earlier, '1.4.0')
        }
        fails('Dependencies differ') { PackageChecks.verifyFabricMetadata(s.artifact, s.target, '1.4.0') }
        s.metadata.depends[required] = s.metadata.depends.remove(other)
        s.binary['fabric.mod.json'] = json(s.metadata)
        archive(s.artifact, s.binary)
        PackageChecks.verifyFabricMetadata(s.artifact, s.target, '1.4.0')
        if (minecraft in ['1.18.2', '1.19.2']) {
            fails('Dependencies differ') { PackageChecks.verifyFabricMetadata(s.artifact, earlier, '1.4.0') }
        }
    }

    private Map specimen() {
        File core = new File(root, 'core/src/main/java/example/Core.java')
        core.parentFile.mkdirs()
        core.bytes = 'package example; class Core {}'.getBytes('UTF-8')
        File artifact = new File(root, 'candidate.jar')
        File sources = new File(root, 'sources.jar')
        Map target = [loader: 'fabric', minecraft: '26.3', java: 25,
                      dependencies: [loader: '0.19.5']]
        Map metadata = [schemaVersion: 1, id: 'cbbg', environment: 'client', version: '1.4.0',
                depends: [fabricloader: '>=0.19.5', minecraft: '26.3', java: '>=25', 'fabric-api': '*'],
                entrypoints: [client: ['example.Client']], mixins: ['cbbg.mixins.json']]
        Map mixin = [required: true, compatibilityLevel: 'JAVA_25', 'package': 'example.mixin',
                client: ['RenderMixin'], refmap: 'cbbg.refmap.json']
        Map<String, byte[]> binary = [
                'fabric.mod.json': json(metadata), 'cbbg.mixins.json': json(mixin),
                'cbbg.refmap.json': json([mappings: [:]]),
                'example/Client.class': header(69),
                'example/mixin/RenderMixin.class': header(69),
                'example/Core.class': header(52)]
        Map<String, byte[]> sourceEntries = ['example/Core.java': core.bytes]
        archive(artifact, binary)
        archive(sources, sourceEntries)
        Map inventory = [schema: 1, sources: [[archive_path: 'example/Core.java',
                source_path: 'core/src/main/java/example/Core.java', sha256: hash(core.bytes)]]]
        File inventoryFile = new File(root, 'inventory.json')
        inventoryFile.bytes = json(inventory)
        [core: core, artifact: artifact, sources: sources, target: target, metadata: metadata,
         mixin: mixin, binary: binary, sourceEntries: sourceEntries,
         inventory: inventory, inventoryFile: inventoryFile]
    }

    @Test
    void validCandidateChecksArtifactMetadataAndSourceInventory() {
        Map s = specimen()
        Map record = [artifact: reference(s.artifact), sources: reference(s.sources),
                      source_inventory: reference(s.inventoryFile)]
        Map result = PackageChecks.verifyCandidatePackage(root, record, s.target, '1.4.0', root)
        assertEquals([classes: 3, core_classes: 1, core_sources: 1], result.packaging)
        assertEquals([declared_classes: 2, mixin_configs: 1], result.metadata)
        assertEquals([java_sources: 1], result.sources)
    }

    private void metadataTemplate(String source, String path, String contents) {
        File file = new File(root, source + '/resources/' + path)
        file.parentFile.mkdirs()
        file.setText(contents, 'UTF-8')
    }

    @Test void forge1182RequiresOnlyItsOwnMinecraftAndForgeVersions() {
        Map target = [minecraft: '1.18.2', buildProfile: 'forge-classic', dependencies: [forge: '40.3.12']]
        assertEquals([version: '1.5.1', loader_major: '40', forge_range: '[40.3.12,)', minecraft_range: '[1.18.2]'],
                PackageChecks.forgeMetadataValues(target, '1.5.1'))
    }

    @Test void forge1192RequiresOnlyItsOwnMinecraftAndForgeVersions() {
        Map target = [minecraft: '1.19.2', buildProfile: 'forge-classic', dependencies: [forge: '43.5.2']]
        assertEquals([version: '1.5.1', loader_major: '43', forge_range: '[43.5.2,)', minecraft_range: '[1.19.2]'],
                PackageChecks.forgeMetadataValues(target, '1.5.1'))
    }

    @ParameterizedTest
    @ValueSource(strings = ['1.7.10', '1.12.2'])
    void legacyForgeRequiresMcmodInfoCorePluginAndConfigFactory(String minecraft) {
        Map s = specimen()
        Map deps = minecraft == '1.7.10' ? [unimixins: '0.3.2', unimixinsMinimum: '0.3.0'] : [mixinBooter: '11.17']
        Map target = [loader: 'forge', minecraft: minecraft, java: 8, buildProfile: 'forge-legacy', dependencies: deps]
        String mod = minecraft == '1.7.10' ? 'unimixins@[0.3.0,)' : 'mixinbooter@[11.17,)'
        String version = '1.5.1+mc' + minecraft + '-forge'
        metadataTemplate('adapters/forge/legacy/common/src/main', 'mcmod.info',
                '[{"version":"${modVersion}","mcversion":"${minecraftVersion}","requiredMods":["${mixinDependency}"],' +
                        '"dependencies":["${mixinDependency}"]}]')
        String manifest = 'Manifest-Version: 1.0\nMixinConfigs: cbbg.forge.mixins.json\n' +
                'FMLCorePlugin: com.qb20nh.cbbg.loading.CbbgLoadingPlugin\nFMLCorePluginContainsFMLMod: true\n\n'
        String config = 'MixinConfigs: cbbg.forge.mixins.json\n'
        if (minecraft == '1.7.10') manifest = manifest.replace(config, '')
        String factory = 'com/qb20nh/cbbg/config/gui/ForgeConfigFactory.class'
        Map entries = [
                'mcmod.info': json([[version: version, mcversion: target.minecraft, requiredMods: [mod], dependencies: [mod]]]),
                'META-INF/MANIFEST.MF': manifest.bytes,
                'example/Core.class': header(52), 'example/mixin/RenderMixin.class': header(52),
                'com/qb20nh/cbbg/CbbgForge.class': header(52),
                'com/qb20nh/cbbg/loading/CbbgLoadingPlugin.class': header(52),
                (factory): header(52),
                'cbbg.forge.mixins.json': json(s.mixin + [compatibilityLevel: 'JAVA_8']),
                'cbbg.refmap.json': json([mappings: ['example/mixin/RenderMixin': [render: 'func_123_a']]])
        ]
        def verify = { Map binary ->
            archive(s.artifact, binary)
            PackageChecks.verifyCandidatePackage(root, [artifact: reference(s.artifact),
                    sources: reference(s.sources), source_inventory: reference(s.inventoryFile)], target, version, root)
        }
        assertEquals([declared_classes: 1, mixin_configs: 1], verify(entries).metadata)
        fails('Packaged loader metadata') { verify(entries + ['mcmod.info': json([])]) }
        fails('Packaged loader metadata') {
            verify(entries + ['mcmod.info': json([[version: version, mcversion: target.minecraft]])])
        }
        fails('Invalid legacy Forge') { verify(entries + ['META-INF/MANIFEST.MF': manifest.replace('true', 'false').bytes]) }
        String wrongManifest = minecraft == '1.7.10' ? manifest.replace('FMLCorePlugin:', config + 'FMLCorePlugin:') :
                manifest.replace(config, '')
        fails('Unexpected Forge MixinConfigs') { verify(entries + ['META-INF/MANIFEST.MF': wrongManifest.bytes]) }
        fails('Missing declared class') { verify(entries.findAll { it.key != factory }) }
        fails('Unexpected Forge nested JARs') { verify(entries + ['extras.jar': new byte[0]]) }
    }

    @Test void forge1165RequiresStandaloneJava8ModAndRefmap() {
        Map s = specimen()
        Map target = [loader: 'forge', minecraft: '1.16.5', java: 8, buildProfile: 'forge-classic',
                      dependencies: [forge: '36.2.42']]
        String version = '1.5.1+mc1.16.5-forge'
        String metadata = 'META-INF/mods.toml'
        metadataTemplate('adapters/forge/classic/src/main', metadata, 'forge="${forge_range}"\nminecraft="${minecraft_range}"')
        Map entries = [
                (metadata): 'forge="[36.2.42,)"\nminecraft="[1.16.5]"'.bytes,
                'META-INF/MANIFEST.MF': 'Manifest-Version: 1.0\nMixinConfigs: cbbg.mixins.json\n\n'.bytes,
                'example/Core.class': header(52), 'example/mixin/RenderMixin.class': header(52),
                'com/qb20nh/cbbg/CbbgForge.class': header(52),
                'com/qb20nh/cbbg/render/ForgeDither.class': header(52),
                'cbbg.mixins.json': json(s.mixin + [compatibilityLevel: 'JAVA_8']),
                'cbbg.refmap.json': json([mappings: ['example/mixin/RenderMixin': [render: 'func_123_a']]])
        ]
        def verify = { Map binary ->
            archive(s.artifact, binary)
            PackageChecks.verifyCandidatePackage(root, [artifact: reference(s.artifact),
                    sources: reference(s.sources), source_inventory: reference(s.inventoryFile)], target, version, root)
        }
        assertEquals([declared_classes: 1, mixin_configs: 1], verify(entries).metadata)
        fails('Unexpected Forge nested JARs') { verify(entries + ['extras.jar': new byte[0]]) }
        fails('Unexpected Forge nested JARs') { verify(entries + ['META-INF/jarjar/metadata.json': json([:])]) }
        fails('Missing or invalid resource') { verify(entries.findAll { it.key != 'cbbg.refmap.json' }) }
        fails('Missing Forge Mixin mappings') { verify(entries + ['cbbg.refmap.json': json([mappings: [:]])]) }
    }

    @Test void forgeCandidateChecksLoaderMetadataAndPinnedMixinExtras() {
        Map s = specimen()
        File extras = new File(root, 'mixinextras-forge-0.5.3.jar')
        archive(extras, ['dependency/Extra.class': header(52)])
        Map target = [loader: 'forge', minecraft: '1.20.1', java: 17, buildProfile: 'forge-classic',
                      dependencies: [forge: '47.4.23', earlyNeoForge: '47.1.106',
                                     mixinExtras: '0.5.3', mixinExtrasSha256: hash(extras.bytes)]]
        String metadata = 'META-INF/mods.toml'
        metadataTemplate('adapters/forge/classic/src/main', metadata,
                'version="${version}"\nloaderVersion="[${loader_major},)"\nforge="${forge_range}"\nminecraft="${minecraft_range}"\n')
        String version = '1.5.1+mc1.20.1-forge'
        byte[] processed = ('version="' + version + '"\nloaderVersion="[47,)"\n' +
                'forge="[47.1.106],[47.4.23,)"\nminecraft="[1.20.1]"\n').getBytes('UTF-8')
        String nested = 'META-INF/jarjar/' + extras.name
        Map entries = s.binary.findAll { it.key != 'fabric.mod.json' } + [
                (metadata): processed, 'example/Client.class': header(61),
                'example/mixin/RenderMixin.class': header(61),
                'cbbg.mixins.json': json(s.mixin + [compatibilityLevel: 'JAVA_17']),
                'META-INF/MANIFEST.MF': 'Manifest-Version: 1.0\nMixinConfigs: cbbg.mixins.json\n\n'.bytes,
                'META-INF/jarjar/metadata.json': json([jars: [[
                        identifier: [group: 'io.github.llamalad7', artifact: 'mixinextras-forge'],
                        version: [range: '[0.5.3,)', artifactVersion: '0.5.3'], path: nested, isObfuscated: false]]]),
                (nested): extras.bytes
        ]
        def verify = { Map binary ->
            archive(s.artifact, binary)
            PackageChecks.verifyCandidatePackage(root, [artifact: reference(s.artifact),
                    sources: reference(s.sources), source_inventory: reference(s.inventoryFile)], target, version, root)
        }
        assertEquals([declared_classes: 1, mixin_configs: 1], verify(entries).metadata)
        fails('Packaged loader metadata differs') { verify(entries + [(metadata): 'wrong version'.bytes]) }
        fails('Packaged MixinExtras differs') { verify(entries + [(nested): 'changed dependency'.bytes]) }
    }

    @ParameterizedTest
    @ValueSource(strings = ['1.21.1', '1.21.11', '26.1.2', '26.2', '26.3', '26.4', '26.4.1'])
    void neoForgeCandidateChecksNestedLibraryIdentityAndDisjointPackages(String minecraft) {
        Map s = specimen()
        boolean gl3 = minecraft == '1.21.1'
        boolean worldClear = minecraft == '26.1.2'
        boolean textureFormat = worldClear || minecraft == '1.21.11'
        int java = gl3 || minecraft == '1.21.11' ? 21 : 25
        Map loaders = ['1.21.1': '21.1.268', '1.21.11': '21.11.48', '26.1.2': '26.1.2.120', '26.2': '26.2.0.93', '26.3': '26.3.0.118',
                       '26.4': '26.4.0.31-beta', '26.4.1': '26.4.1.4-beta']
        String loader = loaders[minecraft]
        Map target = [loader: 'neoforge', minecraft: minecraft, java: java, dependencies: [loader: loader],
                      renderer: gl3 ? 'gl3' : textureFormat ? 'blaze-texture-format' : minecraft == '26.2' ? 'blaze-gpu-format' : 'renderpearl']
        String mixinConfig = NeoForgeSources.mixinConfig(target)
        String secondConfig = 'cbbg.world-clear.mixins.json'
        String metadata = 'META-INF/neoforge.mods.toml'
        String transformer = 'META-INF/accesstransformer.cfg'
        String main = "adapters/neoforge/${minecraft in ['26.4', '26.4.1'] ? '26.3' : minecraft}/src/main"
        String english = 'assets/cbbg/lang/en_us.json'
        String korean = 'assets/cbbg/lang/ko_kr.json'
        String icon = 'assets/cbbg/icon.png'
        Map shared = [(english): json([title: 'CBBG']), (korean): json([title: 'CBBG 설정']), (icon): [1, 2] as byte[]]
        shared.each { String name, byte[] contents ->
            File asset = new File(root, 'src/main/resources/' + name)
            asset.parentFile.mkdirs()
            asset.bytes = contents
        }
        metadataTemplate(main, metadata,
                'modVersion="${modVersion}"\nminecraft="${minecraft}"\nneoforge="${neoforge}"\nlibrary="${libraryVersion}"\n')
        metadataTemplate(main, transformer, 'public example.Target\n')
        metadataTemplate(gl3 ? 'adapters/neoforge/1.21.1/src/library' : 'adapters/neoforge/26.3/src/library',
                metadata, 'version="${libraryVersion}"\n')
        String libraryVersion = "1.0.0-beta.2+mc${minecraft}-neoforge"
        String version = "1.5.1+mc${minecraft}-neoforge"
        File library = new File(root, 'cbbg-lib-' + libraryVersion + '.jar')
        Map libraryEntries = [(metadata): ('version="' + libraryVersion + '"\n').getBytes('UTF-8'),
                              'META-INF/MANIFEST.MF': ('Manifest-Version: 1.0\n' +
                                      'Automatic-Module-Name: com.qb20nh.cbbg.lib\n\n').bytes]
        String shaderPath = gl3 ? 'assets/minecraft/shaders/core/' : 'assets/cbbg/shaders/core/'
        String demoShader = shaderPath + 'cbbg_demo.fsh'
        if (gl3) {
            File source = new File(root, 'libraries/utilities/src/main/resources/com/qb20nh/cbbg/api/shaders/dither.glsl')
            source.parentFile.mkdirs()
            source.bytes = 'void dither() {}'.bytes
            libraryEntries['assets/minecraft/shaders/include/cbbg_dither.glsl'] = source.bytes
        }
        if (textureFormat || gl3) {
            String renderer = gl3 ? 'gl3' : 'gpu'
            List<String> shaders = ['cbbg_dither.fsh', 'cbbg_demo.fsh']
            if (gl3) shaders += ['cbbg_dither.json', 'cbbg_demo.json']
            shaders.each { String file ->
                String name = shaderPath + file
                File shader = new File(root, 'libraries/fabric/src/' + renderer + '/resources/' + name)
                shader.parentFile.mkdirs()
                shader.bytes = '#version 150\n'.bytes
                libraryEntries[name] = shader.bytes
            }
        }
        String nested = 'META-INF/jarjar/' + library.name
        Map entries = s.binary.findAll { !(it.key in ['fabric.mod.json', 'cbbg.mixins.json']) } + [
                (metadata): ('modVersion="' + version + '"\nminecraft="' + minecraft + '"\nneoforge="' + loader +
                        '"\nlibrary="' + libraryVersion + '"\n').getBytes('UTF-8'),
                (transformer): 'public example.Target\n'.bytes,
                (mixinConfig): json(s.mixin + [compatibilityLevel: 'JAVA_' + java]),
                'example/Client.class': header(java + 44), 'example/mixin/RenderMixin.class': header(java + 44)
        ] + shared
        if (worldClear) {
            entries[secondConfig] = json(s.mixin + [compatibilityLevel: 'JAVA_' + java, client: ['ExtraMixin']])
            entries['example/mixin/ExtraMixin.class'] = header(java + 44)
        }
        def verify = { Map binary, String libraryClass, boolean corruptBinding = false, Map extraLibrary = [:] ->
            archive(library, libraryEntries + [(libraryClass): header(java + 44)] + extraLibrary)
            String label = MessageDigest.getInstance('MD5').digest(library.bytes).encodeHex().toString()
            if (corruptBinding) {
                label = '0' * 32
            }
            Map descriptor = [jars: [[identifier: [group: '', artifact: 'com.qb20nh.cbbg.lib'],
                    version: [range: '[' + label + ']', artifactVersion: label], path: nested, isObfuscated: false]]]
            archive(s.artifact, binary + ['META-INF/jarjar/metadata.json': json(descriptor), (nested): library.bytes])
            PackageChecks.verifyCandidatePackage(root, [artifact: reference(s.artifact), sources: reference(s.sources),
                    source_inventory: reference(s.inventoryFile), library: reference(library),
                    library_release: 'lib/v1.0.0-beta.2'], target, version, root)
        }
        ['Dithering', 'DitherOptions', 'NoiseVolume'].each {
            libraryEntries['com/qb20nh/cbbg/api/' + it + '.class'] = header(java + 44)
        }
        fails('Missing CBBG Lib public API: com/qb20nh/cbbg/render/DitherPass.class') {
            verify(entries, 'library/Lib.class')
        }
        libraryEntries['com/qb20nh/cbbg/render/DitherPass.class'] = header(java + 44)
        if (minecraft == '26.2') {
            libraryEntries['com/qb20nh/cbbg/render/DitherPipelines.class'] = header(java + 44)
        }
        if (gl3) {
            libraryEntries['com/qb20nh/cbbg/render/CbbgShaders.class'] = header(java + 44)
            fails('Missing or invalid resource: cbbg_lib.gl3.mixins.json') { verify(entries, 'library/Lib.class') }
            libraryEntries['cbbg_lib.gl3.mixins.json'] = json(s.mixin + [compatibilityLevel: 'JAVA_21',
                    'package': 'com.qb20nh.cbbg.mixin.library', client: ['GameRendererReloadShadersMixin']])
            String mixin = 'com.qb20nh.cbbg.mixin.library.GameRendererReloadShadersMixin'
            fails('Missing declared class: ' + mixin) { verify(entries, 'library/Lib.class') }
            libraryEntries[mixin.replace('.', '/') + '.class'] = header(java + 44)
        }
        int mixinCount = worldClear ? 2 : 1
        assertEquals([declared_classes: mixinCount, mixin_configs: mixinCount], verify(entries, 'library/Lib.class').metadata)
        if (worldClear) {
            fails('Missing or invalid resource: ' + secondConfig) {
                verify(entries.findAll { it.key != secondConfig }, 'library/Lib.class')
            }
        }
        if (textureFormat || gl3) {
            fails('Packaged NeoForge shader differs from source: ' + demoShader) {
                verify(entries, 'library/Lib.class', false, [(demoShader): '#version 330\n'.bytes])
            }
        }
        fails('Missing archive entry: ' + korean) { verify(entries.findAll { it.key != korean }, 'library/Lib.class') }
        fails('Packaged NeoForge resource differs from source: ' + english) {
            verify(entries + [(english): json([title: 'Changed'])], 'library/Lib.class')
        }
        fails('Missing archive entry: ' + icon) { verify(entries.findAll { it.key != icon }, 'library/Lib.class') }
        fails('access transformer differs') { verify(entries + [(transformer): 'different\n'.bytes], 'library/Lib.class') }
        fails('Missing or invalid resource: ' + mixinConfig) {
            verify(entries.findAll { it.key != mixinConfig }, 'library/Lib.class')
        }
        fails('Unexpected NeoForge JarJar') { verify(entries, 'library/Lib.class', true) }
        fails('split packages') { verify(entries, 'example/Lib.class') }
        fails('split packages') {
            verify(entries + ['com/qb20nh/cbbg/render/ModRenderer.class': header(java + 44)], 'library/Lib.class')
        }
    }

    @Test void minecraft1211RequiresMixinExtrasForWrapMethod() {
        Map s = specimen()
        s.target.minecraft = '1.21.1'
        s.target.java = 21
        s.metadata.depends.minecraft = '1.21.1'
        s.metadata.depends.java = '>=21'
        s.metadata.depends.mixinextras = '>=0.4.0'
        s.mixin.compatibilityLevel = 'JAVA_21'
        s.binary['cbbg.mixins.json'] = json(s.mixin)
        s.binary['fabric.mod.json'] = json(s.metadata)
        archive(s.artifact, s.binary)
        assertEquals([declared_classes: 2, mixin_configs: 1],
                PackageChecks.verifyFabricMetadata(s.artifact, s.target, '1.4.0'))
        for (String requirement : [null, '>=0.3.6']) {
            if (requirement == null) {
                s.metadata.depends.remove('mixinextras')
            }
            else {
                s.metadata.depends.mixinextras = requirement
            }
            s.binary['fabric.mod.json'] = json(s.metadata)
            archive(s.artifact, s.binary)
            fails('Dependencies differ from target') {
                PackageChecks.verifyFabricMetadata(s.artifact, s.target, '1.4.0')
            }
        }
    }

    @Test void selectedSharedModulesKeepTheJava8Requirement() {
        Map s = specimen()
        File helper = new File(root, 'core/rendering/src/main/java/example/Helper.java')
        helper.parentFile.mkdirs()
        helper.bytes = 'package example; class Helper {}'.bytes
        s.sourceEntries['example/Helper.java'] = helper.bytes
        archive(s.sources, s.sourceEntries)
        s.inventory.sources.add([archive_path: 'example/Helper.java',
                source_path: 'core/rendering/src/main/java/example/Helper.java', sha256: hash(helper.bytes)])
        s.inventoryFile.bytes = json(s.inventory)
        for (int major : [52, 69]) {
            s.binary['example/Helper.class'] = header(major)
            archive(s.artifact, s.binary)
            Map record = [artifact: reference(s.artifact), sources: reference(s.sources),
                          source_inventory: reference(s.inventoryFile)]
            if (major == 52) {
                assertEquals(2, PackageChecks.verifyCandidatePackage(root, record, s.target, '1.4.0', root)
                        .packaging.core_classes)
            } else {
                fails('Core class is not Java 8') {
                    PackageChecks.verifyCandidatePackage(root, record, s.target, '1.4.0', root)
                }
            }
        }
    }

    @Test void processedCoreClassesUseTheirOriginalJavaBaseline() {
        Map s = specimen()
        File mapping = new File(root, 'mapping.txt')
        mapping.text = 'example.Core -> example.a:\nexample.Client -> example.Client:\nexample.mixin.RenderMixin -> example.mixin.RenderMixin:\n'
        s.sourceEntries['META-INF/cbbg/proguard.map'] = mapping.bytes
        archive(s.sources, s.sourceEntries)
        byte[] original = s.binary.remove('example/Core.class')
        s.binary['example/a.class'] = original
        archive(s.artifact, s.binary)
        assertEquals(1, PackageChecks.verifyArtifact(s.artifact, s.sources, 25,
                [new File(root, 'core/src/main/java')], mapping).core_classes)
        s.binary['example/a.class'] = header(69)
        archive(s.artifact, s.binary)
        fails('Core class is not Java 8') {
            PackageChecks.verifyArtifact(s.artifact, s.sources, 25,
                    [new File(root, 'core/src/main/java')], mapping)
        }
    }

    @Test
    void bytecodeAndCoreSourceFailuresAreRejected() {
        Map s = specimen()
        File coreRoot = new File(root, 'core/src/main/java')
        s.binary['example/Client.class'] = header(70)
        archive(s.artifact, s.binary)
        fails('baseline') { PackageChecks.verifyArtifact(s.artifact, s.sources, 25, coreRoot) }
        s.binary['example/Client.class'] = header(69)
        s.binary['example/Core.class'] = header(61)
        archive(s.artifact, s.binary)
        fails('Core class is not Java 8') { PackageChecks.verifyArtifact(s.artifact, s.sources, 25, coreRoot) }
        s.binary.remove('example/Core.class')
        archive(s.artifact, s.binary)
        fails('Missing core class') { PackageChecks.verifyArtifact(s.artifact, s.sources, 25, coreRoot) }
        s.binary['example/Core.class'] = header(52)
        archive(s.artifact, s.binary)
        s.sourceEntries['example/Core.java'] = 'stale'.bytes
        archive(s.sources, s.sourceEntries)
        fails('core source') { PackageChecks.verifyArtifact(s.artifact, s.sources, 25, coreRoot) }
    }

    @Test
    void productionArchiveRejectsTestDriversAndPreviewClasses() {
        Map s = specimen()
        File coreRoot = new File(root, 'core/src/main/java')
        s.binary['com/qb20nh/cbbg/smoke/Driver.class'] = header(52)
        archive(s.artifact, s.binary)
        fails('Test-only') { PackageChecks.verifyArtifact(s.artifact, s.sources, 25, coreRoot) }
        s.binary.remove('com/qb20nh/cbbg/smoke/Driver.class')
        s.binary['example/Client.class'] = header(69, 65535)
        archive(s.artifact, s.binary)
        fails('preview') { PackageChecks.verifyArtifact(s.artifact, s.sources, 25, coreRoot) }
    }

    @Test
    void metadataRequiresEntrypointsMixinsAndRefmaps() {
        Map s = specimen()
        s.binary.remove('example/Client.class')
        archive(s.artifact, s.binary)
        fails('Missing declared class') { PackageChecks.verifyFabricMetadata(s.artifact, s.target, '1.4.0') }
        s.binary['example/Client.class'] = header(69)
        s.binary.remove('cbbg.refmap.json')
        archive(s.artifact, s.binary)
        fails('resource') { PackageChecks.verifyFabricMetadata(s.artifact, s.target, '1.4.0') }
        s.binary['cbbg.refmap.json'] = json([mappings: [:]])
        s.mixin.client = ['MissingMixin']
        s.binary['cbbg.mixins.json'] = json(s.mixin)
        archive(s.artifact, s.binary)
        fails('Missing declared class') { PackageChecks.verifyFabricMetadata(s.artifact, s.target, '1.4.0') }
        s.mixin.client = ['RenderMixin']
        s.binary['cbbg.mixins.json'] = json(s.mixin)
        s.metadata.version = 'wrong'
        s.binary['fabric.mod.json'] = json(s.metadata)
        archive(s.artifact, s.binary)
        fails('Wrong Fabric metadata') { PackageChecks.verifyFabricMetadata(s.artifact, s.target, '1.4.0') }
    }

    @Test void metadataRequiresBothKnownDependencyLimits() {
        Map s = specimen()
        s.target.dependencies += [minimumFabricApi: '0.160.3+26.3',
                loaderUpperExclusive: '0.20.0', fabricApiUpperExclusive: '0.162.0+26.3']
        s.metadata.depends.fabricloader = '>=0.19.5 <0.20.0'
        s.metadata.depends['fabric-api'] = '>=0.160.3+26.3 <0.162.0+26.3'
        s.binary['fabric.mod.json'] = json(s.metadata)
        archive(s.artifact, s.binary)
        PackageChecks.verifyFabricMetadata(s.artifact, s.target, '1.4.0')
        s.metadata.depends['fabric-api'] = '>=0.160.3+26.3'
        s.binary['fabric.mod.json'] = json(s.metadata)
        archive(s.artifact, s.binary)
        fails('Dependencies differ') { PackageChecks.verifyFabricMetadata(s.artifact, s.target, '1.4.0') }
    }

    @Test void fabricModAcceptsOnlyCataloguedPatches() {
        Map s = specimen()
        s.target.minecraftDependency = '>=26.3 <26.4'
        s.target.compatibleMinecraft = ['26.3.1']
        s.metadata.depends.minecraft = ['26.3', '26.3.1']
        s.binary['fabric.mod.json'] = json(s.metadata)
        archive(s.artifact, s.binary)
        PackageChecks.verifyFabricMetadata(s.artifact, s.target, '1.4.0')
        for (def invalid : ['26.3', '>=26.3 <26.4', ['26.3', '26.3.1', '26.3.2']]) {
            s.metadata.depends.minecraft = invalid
            s.binary['fabric.mod.json'] = json(s.metadata)
            archive(s.artifact, s.binary)
            fails('Dependencies differ') { PackageChecks.verifyFabricMetadata(s.artifact, s.target, '1.4.0') }
        }
    }

    @Test
    void inventoryRejectsTamperingExtraSourcesAndTraversal() {
        Map s = specimen()
        assertEquals([java_sources: 1], PackageChecks.verifySourceInventory(s.sources, s.inventory, root))
        s.core.bytes = 'changed'.bytes
        fails('differs from inventory') { PackageChecks.verifySourceInventory(s.sources, s.inventory, root) }
        s.core.bytes = 'package example; class Core {}'.bytes
        s.sourceEntries['other/Extra.java'] = 'class Extra {}'.bytes
        archive(s.sources, s.sourceEntries)
        fails('Source archive differs') { PackageChecks.verifySourceInventory(s.sources, s.inventory, root) }
        s.sourceEntries.remove('other/Extra.java')
        archive(s.sources, s.sourceEntries)
        for (String path : ['../Core.java', '/Core.java', './Core.java', 'a//Core.java', 'a\\Core.java']) {
            s.inventory.sources[0].source_path = path
            fails('Invalid source path') { PackageChecks.verifySourceInventory(s.sources, s.inventory, root) }
        }
    }

    @Test
    void candidateReferencesRejectChangedFilesAndTraversal() {
        Map s = specimen()
        Map record = [artifact: reference(s.artifact), sources: reference(s.sources),
                      source_inventory: reference(s.inventoryFile)]
        record.source_inventory.sha256 = '0' * 64
        fails('Changed or invalid candidate file') {
            PackageChecks.verifyCandidatePackage(root, record, s.target, '1.4.0', root)
        }
        record.source_inventory = [path: '../inventory.json', sha256: hash(s.inventoryFile.bytes)]
        fails('escaping candidate file') {
            PackageChecks.verifyCandidatePackage(root, record, s.target, '1.4.0', root)
        }
    }

    @Test void malformedMetadataAndDependenciesAreRejected() {
        List<Closure> edits = [
                { it.schemaVersion = true }, { it.id = 'other' }, { it.environment = '*' },
                { it.depends.minecraft = '26.2' }, { it.depends.java = '>=21' },
                { it.depends.fabricloader = '*' }, { it.depends.remove('fabric-api') },
                { it.depends.extra = '*' }, { it.entrypoints = [:] },
                { it.entrypoints.client = [] }, { it.entrypoints.client = 'example.Client' },
                { it.entrypoints.client = [[value: 'example.Client']] },
                { it.entrypoints.client = ['example/Client'] },
                { it.mixins = [] }, { it.mixins = ['cbbg.mixins.json', 'cbbg.mixins.json'] },
                { it.mixins = [false] }]
        edits.each { edit ->
            Map s = specimen()
            edit(s.metadata)
            s.binary['fabric.mod.json'] = json(s.metadata)
            archive(s.artifact, s.binary)
            assertThrows(GradleException) { PackageChecks.verifyFabricMetadata(s.artifact, s.target, '1.4.0') }
        }
        ['[]', '{"id":"cbbg","id":"other"}', '{', '{"x":NaN}'].each { contents ->
            Map s = specimen()
            s.binary['fabric.mod.json'] = contents.bytes
            archive(s.artifact, s.binary)
            assertThrows(GradleException) { PackageChecks.verifyFabricMetadata(s.artifact, s.target, '1.4.0') }
        }
        Map s = specimen()
        fails('Fabric target') { PackageChecks.verifyFabricMetadata(s.artifact, s.target + [loader: 'quilt'], '1.4.0') }
    }

    @Test void malformedMixinConfigurationIsRejected() {
        List<Closure> edits = [
                { it.required = false }, { it.compatibilityLevel = 'JAVA_21' },
                { it.remove('package') }, { it.client = 'RenderMixin' },
                { it.client = [false] }, { it.client = [] }, { it.plugin = 'example.Missing' },
                { it.refmap = '../cbbg.refmap.json' }]
        edits.each { edit ->
            Map s = specimen()
            edit(s.mixin)
            s.binary['cbbg.mixins.json'] = json(s.mixin)
            archive(s.artifact, s.binary)
            assertThrows(GradleException) { PackageChecks.verifyFabricMetadata(s.artifact, s.target, '1.4.0') }
        }
    }

    @Test void invalidInventoriesAndMissingSourcesAreRejected() {
        List<Closure> edits = [
                { it.schema = true }, { it.sources = [] }, { it.sources = [false] },
                { it.sources[0].sha256 = 'BAD' },
                { it.sources.add(new LinkedHashMap(it.sources[0])) },
                { it.sources[0].source_path = 'missing.java' },
                { it.sources[0].archive_path = 'missing.java' }]
        edits.each { edit ->
            Map s = specimen()
            edit(s.inventory)
            assertThrows(GradleException) { PackageChecks.verifySourceInventory(s.sources, s.inventory, root) }
        }
    }

    @Test void excludedResourcesAndBinarySourcesAreRejected() {
        ['cbbg.parity.refmap.json', 'cbbg.parity.mixins.json',
         'com/qb20nh/cbbg/mixin/ShaderFailureMixin.java',
         'assets/cbbg/shaders/post/satin_parity.json', 'cbbg-iris-fixture/example'].each { name ->
            Map s = specimen()
            s.sourceEntries[name] = '{}'.bytes
            archive(s.sources, s.sourceEntries)
            fails('Test-only') { PackageChecks.verifyArtifact(s.artifact, s.sources, 25, new File(root, 'core/src/main/java')) }
        }
        Map s = specimen()
        s.sourceEntries['example/Binary.class'] = header(52)
        archive(s.sources, s.sourceEntries)
        fails('Binary class') { PackageChecks.verifyArtifact(s.artifact, s.sources, 25, new File(root, 'core/src/main/java')) }
    }

    @Test void archiveCorruptionAndDuplicateEntriesAreRejected() {
        for (String kind : ['artifact', 'sources']) {
            Map s = specimen()
            Map entries = new LinkedHashMap(kind == 'artifact' ? s.binary : s.sourceEntries)
            entries['first.txt'] = 'example'.bytes
            entries['other.txt'] = 'example'.bytes
            archive(s[kind], entries)
            byte[] bytes = s[kind].bytes
            // Replace both ZIP filenames while leaving their recorded lengths unchanged.
            byte[] before = 'other.txt'.bytes
            byte[] after = 'first.txt'.bytes
            for (int i = 0; i <= bytes.length - before.length; i++) {
                if (Arrays.equals(Arrays.copyOfRange(bytes, i, i + before.length), before)) {
                    System.arraycopy(after, 0, bytes, i, after.length)
                }
            }
            s[kind].bytes = bytes
            fails('Duplicate archive') { PackageChecks.verifyArtifact(s.artifact, s.sources, 25, new File(root, 'core/src/main/java')) }

            archive(s[kind], entries)
            bytes = s[kind].bytes
            // Change a central-directory CRC, including for a non-class resource.
            for (int i = 0; i < bytes.length - 46; i++) {
                if (bytes[i] == 0x50 && bytes[i + 1] == 0x4b && bytes[i + 2] == 1 && bytes[i + 3] == 2) {
                    bytes[i + 16] = (byte) (bytes[i + 16] ^ 1)
                    break
                }
            }
            s[kind].bytes = bytes
            fails('Corrupt archive') { PackageChecks.verifyArtifact(s.artifact, s.sources, 25, new File(root, 'core/src/main/java')) }
        }
    }
}
