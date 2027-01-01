package cbbg.gradle

import groovy.io.FileType
import org.gradle.api.GradleException

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.jar.Manifest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

class PackageChecks {
    private static final String LEGACY_FORGE_MIXIN = 'cbbg.forge.mixins.json'
    private static final String PACKAGE = 'package'
    private static final String CLASS_SUFFIX = '.class'
    private static final String JAVA_SUFFIX = '.java'

    static final String MINECRAFT_1211_MIXIN_EXTRAS_MINIMUM = '0.4.0'
    private static final List<String> TEST_PREFIXES = [
            'com/qb20nh/cbbg/parity/', 'com/qb20nh/cbbg/gametest/',
            'com/qb20nh/cbbg/smoke/', 'cbbg-iris-fixture/'
    ]
    private static final Set<String> TEST_RESOURCES = [
            'cbbg.parity.mixins.json', 'cbbg.parity.refmap.json',
            'cbbg.scenario-progress.mixins.json', 'cbbg.forge.smoke.mixins.json',
            'com/qb20nh/cbbg/mixin/ShaderFailureMixin.class',
            'com/qb20nh/cbbg/mixin/ShaderFailureMixin.java',
            'assets/cbbg/shaders/post/satin_parity.json'
    ] as Set

    static Map verifyArtifact(File artifact, File sources, int javaVersion, File coreSources) {
        verifyArtifact(artifact, sources, javaVersion, [coreSources])
    }

    static Map verifyArtifact(File artifact, File sources, int javaVersion, Collection<File> sourceRoots,
                              File mapping = null, File sbom = null) {
        if (javaVersion < 8) {
            throw new GradleException('Invalid target Java baseline')
        }
        Map<String, byte[]> expected = [:]
        for (File coreSources : sourceRoots) {
            if (coreSources.isDirectory()) {
                coreSources.eachFileRecurse(FileType.FILES) { File file ->
                    if (file.name.endsWith(JAVA_SUFFIX) && !(file.name in ['package-info.java', 'module-info.java'])) {
                        expected[coreSources.toPath().relativize(file.toPath()).toString().replace('\\', '/')] = file.bytes
                    }
                }
            }
        }
        if (expected.isEmpty()) {
            throw new GradleException('No core sources to verify')
        }
        Set<String> coreNames = expected.keySet().collect { it.substring(0, it.length() - 5) } as Set
        Map<String, String> renamed = mapping == null ? [:] : ProguardMapping.classes(mapping)
        Set<String> coreOutputNames = renamed.findAll { original, output ->
            original.split('\\$', 2)[0] in coreNames
        }.values() as Set
        renamed.keySet().each { original ->
            if (TEST_PREFIXES.any { original.startsWith(it) } || original + CLASS_SUFFIX in TEST_RESOURCES) {
                throw new GradleException('Test class in production mapping: ' + original)
            }
        }
        Set<String> classes = [] as Set
        int coreClasses = 0
        new ZipFile(artifact).withCloseable { ZipFile zip ->
            for (String name : productionEntries(zip)) {
                if (!name.endsWith(CLASS_SUFFIX)) {
                    continue
                }
                byte[] header = zip.getInputStream(zip.getEntry(name)).withCloseable { it.readNBytes(8) }
                if (header.length != 8) {
                    throw new GradleException('Truncated class header: ' + name)
                }
                int magic = ((header[0] & 255) << 24) | ((header[1] & 255) << 16) |
                        ((header[2] & 255) << 8) | (header[3] & 255)
                int minor = ((header[4] & 255) << 8) | (header[5] & 255)
                int major = ((header[6] & 255) << 8) | (header[7] & 255)
                if (magic != (int) 0xCAFEBABE || major < 45 || minor == 65535) {
                    throw new GradleException('Invalid or preview class header: ' + name)
                }
                if (major > javaVersion + 44) {
                    throw new GradleException('Class exceeds target Java baseline: ' + name)
                }
                classes.add(name)
                String base = name.substring(0, name.length() - 6).split('\\$', 2)[0]
                if (mapping == null ? coreNames.contains(base) : coreOutputNames.contains(name.substring(0, name.length() - 6))) {
                    if (major != 52) {
                        throw new GradleException('Core class is not Java 8: ' + name)
                    }
                    coreClasses++
                }
            }
            for (String name : (mapping == null ? coreNames : renamed.values())) {
                if (!classes.contains(name + CLASS_SUFFIX)) {
                    throw new GradleException('Missing core class: ' + name)
                }
            }
        }
        new ZipFile(sources).withCloseable { ZipFile zip ->
            Set<String> names = productionEntries(zip) as Set
            if (names.any { it.endsWith(CLASS_SUFFIX) }) {
                throw new GradleException('Binary class in source archive')
            }
            if (mapping != null && (!names.contains('META-INF/cbbg/proguard.map') ||
                    !Arrays.equals(read(zip, 'META-INF/cbbg/proguard.map'), mapping.bytes))) {
                throw new GradleException('Missing or changed release mapping in source archive')
            }
            if (sbom != null && (!names.contains('META-INF/cbbg/sbom.cdx.json') ||
                    !Arrays.equals(read(zip, 'META-INF/cbbg/sbom.cdx.json'), sbom.bytes))) {
                throw new GradleException('Missing or changed release SBOM in source archive')
            }
            for (Map.Entry<String, byte[]> source : expected.entrySet()) {
                if (!names.contains(source.key) || !Arrays.equals(read(zip, source.key), source.value)) {
                    throw new GradleException('Missing or changed core source: ' + source.key)
                }
            }
        }
        [classes: classes.size(), core_classes: coreClasses, core_sources: expected.size()]
    }

    static Map verifySourceInventory(File sources, Map inventory, File sourceRoot) {
        if (inventory == null || !(inventory.schema instanceof Integer) || inventory.schema != 1) {
            throw new GradleException('Invalid source inventory schema')
        }
        if (!(inventory.sources instanceof List) || inventory.sources.isEmpty()) {
            throw new GradleException('Empty source inventory')
        }
        File root = sourceRoot.canonicalFile
        Map<String, String> expected = [:]
        Set<String> sourcePaths = [] as Set
        for (Object item : inventory.sources) {
            if (!(item instanceof Map)) {
                throw new GradleException('Invalid source inventory entry')
            }
            Map entry = (Map) item
            String archivePath = javaPath(entry.archive_path)
            String sourcePath = javaPath(entry.source_path)
            String hash = entry.sha256
            if (!(hash ==~ /[0-9a-f]{64}/)) {
                throw new GradleException('Invalid source hash: ' + archivePath)
            }
            if (expected.containsKey(archivePath) || !sourcePaths.add(sourcePath)) {
                throw new GradleException('Duplicate source inventory entry: ' + archivePath)
            }
            File file = new File(root, sourcePath).canonicalFile
            if (!file.toPath().startsWith(root.toPath()) || !file.isFile()) {
                throw new GradleException('Missing or invalid source file: ' + sourcePath)
            }
            if (digest(file.bytes) != hash) {
                throw new GradleException('Source file differs from inventory: ' + sourcePath)
            }
            expected[archivePath] = hash
        }
        new ZipFile(sources).withCloseable { ZipFile zip ->
            List<String> names = zip.entries().collect { it.name }
            if (names.size() != names.toSet().size()) {
                throw new GradleException('Duplicate source archive entry')
            }
            Set<String> actual = names.findAll { it.endsWith(JAVA_SUFFIX) } as Set
            if (actual != expected.keySet()) {
                throw new GradleException('Source archive differs from inventory; missing=' +
                        (expected.keySet() - actual).sort() + '; unexpected=' + (actual - expected.keySet()).sort())
            }
            for (Map.Entry<String, String> entry : expected.entrySet()) {
                if (digest(read(zip, entry.key)) != entry.value) {
                    throw new GradleException('Packaged source differs from inventory: ' + entry.key)
                }
            }
        }
        [java_sources: expected.size()]
    }

    // Catalogs predating the alias selection used 'fabric' only on 1.16.5.
    static String fabricApiId(Map target) {
        target.fabricApiId ?: (target.minecraft == '1.16.5' ? 'fabric' : 'fabric-api')
    }

    static Object fabricModMinecraft(Map target) {
        if (target.compatibleMinecraft) return [target.minecraft] + target.compatibleMinecraft
        if (target.buildProfile == 'fabric-upstream') return target.minecraft
        return target.minecraftDependency ?: target.minecraft
    }

    static Map verifyFabricMetadata(File artifact, Map target, String version, String product = 'cbbg',
                                    String libraryDependency = null) {
        boolean legacy = target.loader == 'legacy-fabric' && product == 'cbbg'
        if (target.loader != 'fabric' && !legacy) {
            throw new GradleException('Expected a Fabric target')
        }
        new ZipFile(artifact).withCloseable { ZipFile zip ->
            List<String> names = zip.entries().collect { it.name }
            if (names.size() != names.toSet().size()) {
                throw new GradleException('Duplicate archive entry')
            }
            Set<String> present = names as Set
            Map metadata = jsonResource(zip, present, 'fabric.mod.json')
            Map expected = [schemaVersion: 1, id: product == 'lib' ? 'cbbg_lib' : 'cbbg', version: version, environment: 'client']
            for (Map.Entry entry : expected.entrySet()) {
                if (metadata[entry.key]?.getClass() != entry.value.getClass() || metadata[entry.key] != entry.value) {
                    throw new GradleException('Wrong Fabric metadata: ' + entry.key)
                }
            }
            Map dependencies = [fabricloader: '>=' + (target.dependencies.minimumLoader ?: target.dependencies.loader) +
                    (target.dependencies.loaderUpperExclusive ? ' <' + target.dependencies.loaderUpperExclusive : ''),
                    minecraft: product == 'lib' ? (target.minecraftDependency ?: target.minecraft) : fabricModMinecraft(target),
                    java: '>=' + target.java]
            if (legacy) {
                dependencies['legacy-fabric-resource-loader-v1'] = '>=2.3.2'
            } else if (product != 'lib') {
                String apiId = fabricApiId(target)
                dependencies[apiId] = (target.dependencies.minimumFabricApi ? '>=' + target.dependencies.minimumFabricApi : '*') +
                        (target.dependencies.fabricApiUpperExclusive ? ' <' + target.dependencies.fabricApiUpperExclusive : '')
            }
            if (libraryDependency != null) {
                dependencies.cbbg_lib = libraryDependency
            }
            if (product == 'cbbg' && target.minecraft == '1.21.1') {
                dependencies.mixinextras = '>=' + MINECRAFT_1211_MIXIN_EXTRAS_MINIMUM
            }
            if (metadata.depends != dependencies) {
                throw new GradleException("Dependencies differ from target ${target.minecraft}: " +
                        "${artifact.name}; expected ${dependencies}, found ${metadata.depends}")
            }
            if (product == 'lib') {
                if (metadata.entrypoints != null && (!(metadata.entrypoints instanceof Map) || !metadata.entrypoints.isEmpty())) {
                    throw new GradleException('CBBG Lib must not declare CBBG client entrypoints')
                }
                if (present.any { it.startsWith('com/qb20nh/cbbg/config/') || it == 'com/qb20nh/cbbg/CbbgClient.class' }) {
                    throw new GradleException('CBBG Lib must not contain CBBG client settings or initialization')
                }
                verifyLibraryApi(present, target)
                List<String> resources = target.renderer == 'gl3' ?
                        ['assets/minecraft/shaders/core/cbbg_dither.fsh', 'assets/minecraft/shaders/core/cbbg_demo.fsh',
                         'assets/minecraft/shaders/include/cbbg_dither.glsl'] :
                        ['assets/cbbg/shaders/core/cbbg_dither.fsh', 'assets/cbbg/shaders/core/cbbg_demo.fsh',
                         'assets/cbbg/shaders/include/dither.glsl']
                if (target.renderer in ['blaze-gpu-format', 'renderpearl']) {
                    resources.remove('assets/cbbg/shaders/core/cbbg_demo.fsh')
                }
                resources.each { name ->
                    if (!present.contains(name)) {
                        throw new GradleException('Missing CBBG Lib shader resource: ' + name)
                    }
                }
                boolean gl3 = target.renderer == 'gl3'
                if (gl3) {
                    if (metadata.mixins != ['cbbg_lib.gl3.mixins.json']) {
                        throw new GradleException('Unexpected CBBG Lib mixins')
                    }
                    verifyLibraryShaderMixin(zip, present, target)
                } else if (metadata.mixins != null && metadata.mixins != []) {
                    throw new GradleException('Unexpected CBBG Lib mixins')
                }
                return [declared_classes: gl3 ? 1 : 0, mixin_configs: gl3 ? 1 : 0]
            }
            String initialization = legacy ? 'preLaunch' : 'client'
            if (!(metadata.entrypoints instanceof Map) || !metadata.entrypoints[initialization]) {
                throw new GradleException('Missing ' + initialization + ' entrypoint')
            }
            int declared = 0
            for (Map.Entry entry : ((Map) metadata.entrypoints).entrySet()) {
                if (!(entry.value instanceof List) || entry.value.isEmpty()) {
                    throw new GradleException('Invalid entrypoint list: ' + entry.key)
                }
                for (Object name : (List) entry.value) {
                    checkClass(present, name)
                    declared++
                }
            }
            Object mixins = metadata.mixins
            if (!(mixins instanceof List) || mixins.isEmpty() ||
                    mixins.any { !(it instanceof String) } || mixins.size() != mixins.toSet().size()) {
                throw new GradleException('Invalid mixin configuration list')
            }
            for (String name : (List<String>) mixins) {
                declared += verifyMixinConfiguration(zip, present, name,
                        jsonResource(zip, present, name), (int) target.java)
            }
            [declared_classes: declared, mixin_configs: mixins.size()]
        }
    }

    static void verifyForgeMetadata(File artifact, File resources, int javaVersion,
                                    File mixinExtras, String mixinExtrasVersion, boolean modern = false,
                                    String mixin = modern ? 'cbbg.renderpearl.mixins.json' : 'cbbg.mixins.json',
                                    boolean earlyLoader = false) {
        new ZipFile(artifact).withCloseable { ZipFile zip ->
            Set<String> present = productionEntries(zip) as Set
            String mods = mixin == LEGACY_FORGE_MIXIN ? 'mcmod.info' : 'META-INF/mods.toml'
            if (!new File(resources, mods).isFile() || !present.contains('META-INF/MANIFEST.MF')) {
                throw new GradleException('Missing Forge metadata or manifest')
            }
            resources.eachFileRecurse(FileType.FILES) { File file ->
                String path = resources.toPath().relativize(file.toPath()).toString().replace(File.separatorChar, '/' as char)
                if (!present.contains(path) || !Arrays.equals(read(zip, path), file.bytes)) {
                    throw new GradleException('Packaged Forge resource differs from processed output: ' + path)
                }
            }
            verifyForgeArchive(zip, present, javaVersion, mixinExtrasVersion,
                    mixinExtras == null ? null : CandidateFiles.sha256(mixinExtras), modern, mixin, earlyLoader)
        }
    }

    static String forgeMixinConfig(Map target) {
        if (target.buildProfile == 'forge-legacy') return LEGACY_FORGE_MIXIN
        if (target.renderer == 'gl3') return 'cbbg.gl3.mixins.json,cbbg_lib.gl3.mixins.json'
        if (target.renderer == 'blaze-texture-format') {
            if (target.minecraft == '1.21.11') return 'cbbg.blaze-texture-format.mixins.json'
            return 'cbbg.blaze-texture-format.mixins.json,cbbg.world-clear.mixins.json'
        }
        target.renderer == 'renderpearl' ? 'cbbg.renderpearl.mixins.json' : 'cbbg.mixins.json'
    }

    static String forgeAdapter(Map target) {
        if (target.buildProfile == 'forge-legacy') return 'legacy/common'
        if (target.buildProfile == 'forge-classic') return 'classic'
        TargetCatalog.usesRenderSubpasses(target) ? '26.4' : target.minecraft
    }

    static Map legacyForgeMixin(Map target) {
        Map deps = target.dependencies
        if (target.minecraft == '1.7.10' && deps.unimixins) {
            return [id: 'unimixins', minimum: deps.unimixinsMinimum ?: deps.unimixins]
        }
        if (target.minecraft == '1.12.2' && deps.mixinBooter) {
            return [id: 'mixinbooter', minimum: deps.mixinBooter]
        }
        throw new GradleException('Missing legacy Forge Mixin provider for ' + target.minecraft)
    }

    // Modern Forge and NeoForge templates supply the outer brackets of the Maven exact ranges.
    static String forgeMinecraftVersions(Map target) {
        ([target.minecraft] + (target.compatibleMinecraft ?: [])).join('],[')
    }

    static Map forgeMetadataValues(Map target, String version) {
        if (target.buildProfile == 'forge-legacy') {
            Map provider = legacyForgeMixin(target)
            return [modVersion: version, minecraftVersion: target.minecraft,
                    mixinDependency: provider.id + '@[' + provider.minimum + ',)']
        }
        String forge = target.dependencies.forge
        if (target.buildProfile == 'forge-modern') {
            return [version: version, loader_major: forge.tokenize('.').first(),
                    forge_version: forge, minecraft_version: forgeMinecraftVersions(target)]
        }
        if (target.minecraft in ['1.16.5', '1.18.2', '1.19.2']) {
            return [version: version, loader_major: forge.tokenize('.').first(),
                    forge_range: '[' + forge + ',)', minecraft_range: '[' + target.minecraft + ']']
        }
        // Early NeoForge 1.20.1 also advertises the forge mod ID.
        [version: version, loader_major: forge.tokenize('.').first(),
         forge_range: "[${target.dependencies.earlyNeoForge}],[${forge},)".toString(),
         minecraft_range: '[' + target.minecraft + ']']
    }

    private static Map verifyForgeArchive(ZipFile zip, Set<String> present, int javaVersion,
                                          String mixinExtrasVersion, String dependencyHash, boolean modern,
                                          String mixin, boolean earlyLoader) {
        Manifest manifest = new Manifest(new ByteArrayInputStream(read(zip, 'META-INF/MANIFEST.MF')))
        // UniMixins registers the config via IEarlyMixinLoader. Declaring it twice can apply hooks twice.
        if (manifest.mainAttributes.getValue('MixinConfigs') != (earlyLoader ? null : mixin)) {
            throw new GradleException('Unexpected Forge MixinConfigs manifest entry')
        }
        if (modern) {
            if (manifest.mainAttributes.getValue('Automatic-Module-Name') != 'cbbg' ||
                    !present.contains('META-INF/accesstransformer.cfg')) {
                throw new GradleException('Invalid modern Forge module, access transformer or named Mixin metadata')
            }
            checkClass(present, 'com.qb20nh.cbbg.CbbgForge')
        }
        List<String> configs = mixin.tokenize(',')
        int mixins = 0
        for (String name : configs) {
            Map config = jsonResource(zip, present, name)
            if (modern && config.containsKey('refmap')) {
                throw new GradleException('Invalid modern Forge module, access transformer or named Mixin metadata')
            }
            if (!modern && config.refmap != 'cbbg.refmap.json') {
                throw new GradleException('Missing classic Forge Mixin refmap declaration')
            }
            // Modern Forge still runs Mixin 0.8.7 with a Java 21 compatibility label.
            mixins += verifyMixinConfiguration(zip, present, name, config, modern ? 21 : javaVersion)
        }

        String nested = 'META-INF/jarjar/mixinextras-forge-' + mixinExtrasVersion + '.jar'
        Set<String> nestedJars = present.findAll { it.endsWith('.jar') } as Set
        if (!modern && javaVersion == 8 && mixinExtrasVersion == null && dependencyHash == null) {
            if (nestedJars || present.contains('META-INF/jarjar/metadata.json')) {
                throw new GradleException('Unexpected Forge nested JARs')
            }
            checkClass(present, 'com.qb20nh.cbbg.CbbgForge')
            if (mixin == LEGACY_FORGE_MIXIN) {
                String plugin = 'com.qb20nh.cbbg.loading.CbbgLoadingPlugin'
                if (manifest.mainAttributes.getValue('FMLCorePlugin') != plugin ||
                        manifest.mainAttributes.getValue('FMLCorePluginContainsFMLMod') != 'true') {
                    throw new GradleException('Invalid legacy Forge core plugin manifest')
                }
                checkClass(present, plugin)
                checkClass(present, 'com.qb20nh.cbbg.config.gui.ForgeConfigFactory')
            } else {
                checkClass(present, 'com.qb20nh.cbbg.render.ForgeDither')
            }
            Map refmap = jsonResource(zip, present, 'cbbg.refmap.json')
            if (!(refmap.mappings instanceof Map) || !refmap.mappings) {
                throw new GradleException('Missing Forge Mixin mappings')
            }
            return [declared_classes: mixins, mixin_configs: configs.size()]
        }
        if (nestedJars != ([nested] as Set)) {
            throw new GradleException('Unexpected Forge nested JARs')
        }
        Map metadata = jsonResource(zip, present, 'META-INF/jarjar/metadata.json')
        String range = '[' + mixinExtrasVersion + ',)'
        if (metadata.jars != [[identifier: [group: 'io.github.llamalad7', artifact: 'mixinextras-forge'],
                               version: [range: range, artifactVersion: mixinExtrasVersion],
                               path: nested, isObfuscated: false]]) {
            throw new GradleException('Unexpected Forge JarJar dependency metadata')
        }
        if (digest(read(zip, nested)) != dependencyHash) {
            throw new GradleException('Packaged MixinExtras differs from the resolved dependency')
        }
        [declared_classes: mixins, mixin_configs: configs.size()]
    }

    private static void verifyMetadataTemplate(ZipFile zip, File template, String entry, Map values) {
        String expected = template.getText('UTF-8')
        values.each { key, value -> expected = expected.replace('${' + key + '}', value.toString()) }
        if (!Arrays.equals(read(zip, entry), expected.getBytes('UTF-8'))) {
            throw new GradleException('Packaged loader metadata differs from the source template: ' + entry)
        }
    }

    private static Map verifyForgeCandidate(File artifact, Map target, String version, File sourceRoot) {
        String entry = target.buildProfile == 'forge-legacy' ? 'mcmod.info' : 'META-INF/mods.toml'
        String adapter = forgeAdapter(target)
        File template = new File(sourceRoot, "adapters/forge/${adapter}/src/main/resources/${entry}")
        new ZipFile(artifact).withCloseable { ZipFile zip ->
            verifyMetadataTemplate(zip, template, entry, forgeMetadataValues(target, version))
            verifyForgeArchive(zip, productionEntries(zip) as Set, target.java as int,
                    target.dependencies.mixinExtras as String, target.dependencies.mixinExtrasSha256 as String,
                    target.buildProfile == 'forge-modern', forgeMixinConfig(target),
                    target.buildProfile == 'forge-legacy' && target.minecraft == '1.7.10')
        }
    }

    private static void verifyLibraryApi(Set<String> present, Map target) {
        ['com/qb20nh/cbbg/api/Dithering.class', 'com/qb20nh/cbbg/api/DitherOptions.class',
         'com/qb20nh/cbbg/api/NoiseVolume.class', 'com/qb20nh/cbbg/render/DitherPass.class'].each { name ->
            if (!present.contains(name)) {
                throw new GradleException('Missing CBBG Lib public API: ' + name)
            }
        }
        String helper = target.minecraft == '26.2' ? 'DitherPipelines' :
                target.renderer == 'gl3' ? 'CbbgShaders' : null
        if (helper != null) {
            checkClass(present, 'com.qb20nh.cbbg.render.' + helper)
        }
    }

    private static void verifyLibraryShaderMixin(ZipFile zip, Set<String> present, Map target) {
        Map config = jsonResource(zip, present, 'cbbg_lib.gl3.mixins.json')
        if (config.required != true || config.compatibilityLevel != 'JAVA_' + target.java ||
                config[PACKAGE] != 'com.qb20nh.cbbg.mixin.library' ||
                config.client != ['GameRendererReloadShadersMixin'] ||
                config.get('mixins', []) != [] || config.get('server', []) != []) {
            throw new GradleException('Invalid CBBG Lib shader lifecycle mixin')
        }
        checkClass(present, 'com.qb20nh.cbbg.mixin.library.GameRendererReloadShadersMixin')
    }

    static Map verifyNeoForgeLibrary(File artifact, Map target, String version, File sourceRoot) {
        String entry = 'META-INF/neoforge.mods.toml'
        File template = new File(sourceRoot, "${NeoForgeSources.libraryResources(target)}/${entry}")
        new ZipFile(artifact).withCloseable { ZipFile zip ->
            verifyMetadataTemplate(zip, template, entry, [libraryVersion: version])
            Manifest manifest = new Manifest(new ByteArrayInputStream(read(zip, 'META-INF/MANIFEST.MF')))
            if (manifest.mainAttributes.getValue('Automatic-Module-Name') != 'com.qb20nh.cbbg.lib') {
                throw new GradleException('Unexpected NeoForge library module name')
            }
            Set<String> present = productionEntries(zip) as Set
            verifyLibraryApi(present, target)
            if (target.renderer == 'gl3') {
                verifyLibraryShaderMixin(zip, present, target)
                String core = 'assets/minecraft/shaders/core/'
                String include = 'assets/minecraft/shaders/include/cbbg_dither.glsl'
                Map shaders = [(include): 'libraries/utilities/src/main/resources/com/qb20nh/cbbg/api/shaders/dither.glsl']
                ['cbbg_dither.fsh', 'cbbg_demo.fsh', 'cbbg_dither.json', 'cbbg_demo.json'].each { file ->
                    shaders[core + file] = 'libraries/fabric/src/gl3/resources/' + core + file
                }
                shaders.each { name, path ->
                    if (!Arrays.equals(read(zip, name), new File(sourceRoot, path).bytes)) {
                        throw new GradleException('Packaged NeoForge shader differs from source: ' + name)
                    }
                }
            } else if (target.renderer == 'blaze-texture-format') {
                File shaderRoot = new File(sourceRoot, 'libraries/fabric/src/gpu/resources')
                ['cbbg_dither.fsh', 'cbbg_demo.fsh'].each { shader ->
                    String name = "assets/cbbg/shaders/core/${shader}"
                    if (!Arrays.equals(read(zip, name), new File(shaderRoot, name).bytes)) {
                        throw new GradleException("Packaged NeoForge shader differs from source: ${name}")
                    }
                }
            }
            int mixins = target.renderer == 'gl3' ? 1 : 0
            [declared_classes: mixins, mixin_configs: mixins]
        }
    }

    private static Set<String> javaPackages(ZipFile zip) {
        productionEntries(zip).findAll { it.endsWith('.class') && it.contains('/') }
                .collect { it.substring(0, it.lastIndexOf('/')) } as Set
    }

    static Map verifyNeoForgeMetadata(File artifact, File library, Map target, String version,
                                      String libraryVersion, File sourceRoot) {
        verifyNeoForgeLibrary(library, target, libraryVersion, sourceRoot)
        String entry = 'META-INF/neoforge.mods.toml'
        File resources = new File(sourceRoot, NeoForgeSources.adapterRoot(target) + '/main/resources')
        new ZipFile(artifact).withCloseable { ZipFile zip ->
            Set<String> present = productionEntries(zip) as Set
            verifyMetadataTemplate(zip, new File(resources, entry), entry,
                    [minecraft: forgeMinecraftVersions(target), neoforge: target.dependencies.loader,
                     libraryVersion: libraryVersion, modVersion: version])
            verifyNeoForgeSharedAssets(zip, sourceRoot)
            String transformer = 'META-INF/accesstransformer.cfg'
            if (!Arrays.equals(read(zip, transformer), new File(resources, transformer).bytes)) {
                throw new GradleException('Packaged NeoForge access transformer differs from source')
            }
            List<String> configs = NeoForgeSources.mixinConfigs(target)
            int mixins = configs.sum { config ->
                verifyMixinConfiguration(zip, present, config, jsonResource(zip, present, config), target.java as int)
            } as int
            String nested = 'META-INF/jarjar/' + library.name
            if ((present.findAll { it.endsWith('.jar') } as Set) != ([nested] as Set) ||
                    !Arrays.equals(read(zip, nested), library.bytes)) {
                throw new GradleException('Packaged NeoForge library differs from the candidate library')
            }
            // ModDevGradle uses the local library file's MD5 as its JarJar version.
            String nestedVersion = MessageDigest.getInstance('MD5').digest(library.bytes).encodeHex().toString()
            Map descriptor = jsonResource(zip, present, 'META-INF/jarjar/metadata.json')
            if (descriptor.jars != [[identifier: [group: '', artifact: 'com.qb20nh.cbbg.lib'],
                                     version: [range: '[' + nestedVersion + ']', artifactVersion: nestedVersion],
                                     path: nested, isObfuscated: false]]) {
                throw new GradleException('Unexpected NeoForge JarJar dependency metadata')
            }
            new ZipFile(library).withCloseable { ZipFile nestedJar ->
                Set overlap = javaPackages(zip).intersect(javaPackages(nestedJar))
                if (overlap) {
                    throw new GradleException("NeoForge mod and library have split packages: ${overlap.sort()}")
                }
            }
            [declared_classes: mixins, mixin_configs: configs.size()]
        }
    }

    private static void verifyNeoForgeSharedAssets(ZipFile zip, File sourceRoot) {
        File resources = new File(sourceRoot, 'src/main/resources')
        String lang = 'assets/cbbg/lang'
        List<String> names = ['assets/cbbg/icon.png', "${lang}/en_us.json".toString()]
        names.addAll(new File(resources, lang).listFiles()?.findAll {
            it.isFile() && it.name.endsWith('.json') && it.name != 'en_us.json'
        }?.collect { "${lang}/${it.name}".toString() } ?: [])
        names.each { String name ->
            if (!Arrays.equals(read(zip, name), new File(resources, name).bytes)) {
                throw new GradleException("Packaged NeoForge resource differs from source: ${name}")
            }
        }
    }

    private static int verifyMixinConfiguration(ZipFile zip, Set<String> present, String name, Map config,
                                                int javaVersion) {
        if (config.required != true) {
            throw new GradleException('Mixin configuration must be required: ' + name)
        }
        if (config.compatibilityLevel != 'JAVA_' + javaVersion) {
            throw new GradleException('Mixin Java version differs from target: ' + name)
        }
        if (!(config[PACKAGE] instanceof String) || !config[PACKAGE]) {
            throw new GradleException('Missing mixin package: ' + name)
        }
        int count = 0
        for (String section : ['client', 'mixins', 'server']) {
            Object entries = config.get(section, [])
            if (!(entries instanceof List)) {
                throw new GradleException('Invalid mixin class list: ' + name)
            }
            for (Object entry : (List) entries) {
                if (!(entry instanceof String)) {
                    throw new GradleException('Invalid mixin class: ' + name)
                }
                checkClass(present, config[PACKAGE] + '.' + entry)
                count++
            }
        }
        if (!count) {
            throw new GradleException('Empty mixin configuration: ' + name)
        }
        if (config.containsKey('plugin')) {
            checkClass(present, config.plugin)
        }
        if (config.containsKey('refmap')) {
            jsonResource(zip, present, config.refmap)
        }
        count
    }

    static Map verifyCandidatePackage(File base, Map targetRecord, Map specification,
                                      String version, File sourceRoot, String product = 'cbbg') {
        if (!targetRecord.containsKey('source_inventory')) {
            throw new GradleException('Candidate is missing its source inventory')
        }
        File artifact = CandidateFiles.checked(base, (Map) targetRecord.artifact)
        File sources = CandidateFiles.checked(base, (Map) targetRecord.sources)
        File inventoryFile = CandidateFiles.checked(base, (Map) targetRecord.source_inventory)
        Object inventory = CandidateFiles.read(inventoryFile)
        if (!(inventory instanceof Map)) {
            throw new GradleException('Invalid source inventory schema')
        }
        Map sourceCheck = verifySourceInventory(sources, (Map) inventory, sourceRoot)
        Set<File> sharedRoots = [new File(sourceRoot, product == 'lib' ? 'libraries/utilities/src/main/java' : 'core/src/main/java')] as Set
        inventory.sources.each { entry ->
            def match = entry.source_path =~ /^(core\/(?:[^\/]+\/)?src\/main\/java)\//
            if (product == 'cbbg' && match.find()) {
                sharedRoots.add(new File(sourceRoot, match.group(1)))
            }
        }
        [packaging: verifyArtifact(artifact, sources, (int) specification.java,
                sharedRoots, targetRecord.mapping == null ? null : CandidateFiles.checked(base, (Map) targetRecord.mapping),
                targetRecord.sbom == null ? null : CandidateFiles.checked(base, (Map) targetRecord.sbom)),
         metadata: verifyCandidateMetadata(base, artifact, targetRecord, specification, version, sourceRoot, product),
         sources: sourceCheck]
    }

    private static Map verifyCandidateMetadata(File base, File artifact, Map record, Map target,
                                              String version, File sourceRoot, String product) {
        if (target.loader == 'forge') {
            if (product != 'cbbg' || record.containsKey('library')) {
                throw new GradleException('Unexpected Forge library artifact')
            }
            return verifyForgeCandidate(artifact, target, version, sourceRoot)
        }
        if (target.loader == 'neoforge') {
            if (product == 'lib') {
                return verifyNeoForgeLibrary(artifact, target, version, sourceRoot)
            }
            if (!(record.library instanceof Map) || !(record.library_release instanceof String)) {
                throw new GradleException('NeoForge candidate requires its exact nested library and release identity')
            }
            ReleaseIdentity identity = ReleaseIdentity.parse(record.library_release as String)
            identity.requireProduct('lib')
            identity.requireTargets([target])
            String libraryVersion = CandidateManifest.packageVersion(identity.tag, target)
            File library = CandidateFiles.checked(base, record.library as Map)
            if (library.name != 'cbbg-lib-' + libraryVersion + '.jar') {
                throw new GradleException('NeoForge library filename differs from its release identity')
            }
            return verifyNeoForgeMetadata(artifact, library, target, version, libraryVersion, sourceRoot)
        }
        String libraryRequirement = null
        if (product == 'cbbg' && record.containsKey('library')) {
            verifyNestedLibrary(artifact, CandidateFiles.checked(base, record.library as Map))
            libraryRequirement = ReleaseIdentity.parse((record.library_release ?: 'lib/v1.0.0') as String)
                    .libraryRequirement
        }
        verifyFabricMetadata(artifact, target, version, product, libraryRequirement)
    }


    static void verifyNestedLibrary(File artifact, File library) {
        new ZipFile(artifact).withCloseable { ZipFile zip ->
            Set<String> outer = zip.entries().collect { it.name } as Set
            Map metadata = jsonResource(zip, outer, 'fabric.mod.json')
            String path = 'META-INF/jars/' + library.name
            if (outer.any { it.startsWith('META-INF/jars/cbbg-lib-') && it.endsWith('.jar') && it != path }) {
                throw new GradleException('Unexpected nested CBBG Lib; rebuild after changing its version')
            }
            if (metadata.jars != [[file: path]]) {
                throw new GradleException('CBBG must declare its single nested library')
            }
            ZipEntry entry = zip.getEntry(path)
            if (entry == null) {
                throw new GradleException('Missing nested CBBG Lib: ' + path)
            }
            byte[] bytes = zip.getInputStream(entry).withCloseable { it.bytes }
            if (!Arrays.equals(bytes, library.bytes)) {
                throw new GradleException('Nested CBBG Lib differs from the standalone artifact')
            }
            Set<String> nested = [] as Set
            new ZipInputStream(new ByteArrayInputStream(bytes)).withCloseable { stream ->
                ZipEntry item
                while ((item = stream.nextEntry) != null) {
                    if (!nested.add(item.name)) {
                        throw new GradleException('Duplicate entry in nested CBBG Lib: ' + item.name)
                    }
                }
            }
            Set<String> duplicateClasses = outer.intersect(nested).findAll { it.endsWith(CLASS_SUFFIX) } as Set
            if (duplicateClasses) {
                throw new GradleException('CBBG and CBBG Lib contain duplicate classes: ' + duplicateClasses.sort())
            }
            if (outer.any { it.startsWith('com/qb20nh/cbbg/api/') ||
                    it.startsWith('com/qb20nh/cbbg/lib/internal/') ||
                    it == 'com/qb20nh/cbbg/render/DitherPass.class' ||
                    it.startsWith('assets/cbbg/shaders/') ||
                    it.startsWith('assets/minecraft/shaders/') }) {
                throw new GradleException('Library functionality is packaged outside the nested library')
            }
        }
    }

    private static List<String> productionEntries(ZipFile zip) {
        List<String> names = []
        Set<String> seen = [] as Set
        for (ZipEntry entry : zip.entries()) {
            String name = entry.name
            if (!seen.add(name)) {
                throw new GradleException('Duplicate archive entry: ' + name)
            }
            if (TEST_PREFIXES.any { name.startsWith(it) } || TEST_RESOURCES.contains(name)) {
                throw new GradleException('Test-only entry in production archive: ' + name)
            }
            byte[] bytes = zip.getInputStream(entry).withCloseable { it.bytes }
            CRC32 crc = new CRC32()
            crc.update(bytes)
            if (entry.crc != crc.value) {
                throw new GradleException('Corrupt archive entry: ' + name)
            }
            names.add(name)
        }
        names
    }

    private static String javaPath(Object value) {
        if (!(value instanceof String) || !value || value.contains('\\') ||
                value.startsWith('/') || value ==~ /^[A-Za-z]:.*/ ||
                value.split('/', -1).any { !it || it in ['.', '..'] }) {
            throw new GradleException('Invalid source path: ' + value)
        }
        if (!value.endsWith(JAVA_SUFFIX)) {
            throw new GradleException('Expected Java source: ' + value)
        }
        value
    }

    private static Map jsonResource(ZipFile zip, Set<String> names, Object name) {
        if (!(name instanceof String) || !name || name.startsWith('/') ||
                name.contains('\\') || name.split('/', -1).any { !it || it in ['.', '..'] } ||
                !names.contains(name)) {
            throw new GradleException('Missing or invalid resource: ' + name)
        }
        Object parsed
        try {
            String contents = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(read(zip, name))).toString()
            parsed = CandidateFiles.parse(new StringReader(contents))
        } catch (Exception ignored) {
            throw new GradleException('Invalid JSON: ' + name)
        }
        if (!(parsed instanceof Map)) {
            throw new GradleException('Expected JSON object: ' + name)
        }
        (Map) parsed
    }

    private static void checkClass(Set<String> names, Object name) {
        if (!(name instanceof String) || !(name ==~ /[A-Za-z_$][A-Za-z0-9_$]*(\.[A-Za-z_$][A-Za-z0-9_$]*)*/)) {
            throw new GradleException('Invalid class name: ' + name)
        }
        if (!names.contains(name.replace('.', '/') + CLASS_SUFFIX)) {
            throw new GradleException('Missing declared class: ' + name)
        }
    }

    private static byte[] read(ZipFile zip, String name) {
        def entry = zip.getEntry(name)
        if (entry == null) {
            throw new GradleException('Missing archive entry: ' + name)
        }
        zip.getInputStream(entry).withCloseable { it.bytes }
    }

    private static String digest(byte[] bytes) {
        MessageDigest.getInstance('SHA-256').digest(bytes).encodeHex().toString()
    }
}
