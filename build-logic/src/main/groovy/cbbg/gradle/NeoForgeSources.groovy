package cbbg.gradle

final class NeoForgeSources {
    private static final String PACKAGE = 'com/qb20nh/cbbg/'
    private static final String EXISTING_ADAPTER = 'adapters/neoforge/26.3/src'

    private NeoForgeSources() {}

    static String adapterRoot(Map target) {
        target.renderer == 'renderpearl' ? EXISTING_ADAPTER : "adapters/neoforge/${target.minecraft}/src"
    }

    static String librarySourceRoot() {
        EXISTING_ADAPTER + '/library'
    }

    static String libraryResources(Map target) {
        target.renderer == 'gl3' ? 'adapters/neoforge/1.21.1/src/library/resources' : librarySourceRoot() + '/resources'
    }

    static String mixinConfig(Map target) {
        if (target.renderer == 'gl3') return 'cbbg.gl3.mixins.json'
        if (target.renderer == 'blaze-texture-format') {
            return 'cbbg.blaze-texture-format.mixins.json'
        }
        target.minecraft == '26.2' ? 'cbbg.mixins.json' : 'cbbg.renderpearl.mixins.json'
    }

    static List<String> mixinConfigs(Map target) {
        List<String> configs = [mixinConfig(target)]
        if (target.renderer == 'gl3') configs.add('cbbg_lib.gl3.mixins.json')
        if (target.minecraft == '26.1.2') {
            configs.add('cbbg.world-clear.mixins.json')
        }
        configs
    }

    static Map layout(Map target, Map fabric, Map owner = fabric) {
        boolean nativeGpuFormat = target.renderer == 'blaze-gpu-format'
        boolean textureFormat = target.renderer == 'blaze-texture-format'
        boolean validationTextures = target.minecraft == '1.21.11'
        Map result = FabricSources.layout(fabric, owner)
        List<String> loaderServices = ['command/CommandPlatform.java', 'platform/LoaderPlatform.java']
                .collect { PACKAGE + it }
        List<String> excluded = ['CbbgEarlyInit', 'CbbgLanguageAdapter',
                                 'compat/modmenu/CbbgModMenuApi', 'compat/sodium/CbbgSodiumConfig',
                                 'render/HudPlatform',
                                 'mixin/DebugScreenEntriesMixin',
                                 nativeGpuFormat ? 'CbbgFabricClient' : 'CbbgClient']
                .collect { PACKAGE + it + '.java' } + loaderServices
        if (!textureFormat) {
            excluded << PACKAGE + 'render/WindowRenderPass.java'
        }
        if (target.renderer == 'gl3') excluded << PACKAGE + 'render/Gl3Platform.java'
        if (validationTextures) {
            excluded << PACKAGE + 'render/TextureAccess.java'
        }
        result.main.java.each { it.excludes += excluded }
        result.main.resources.each { it.excludes += ['fabric.mod.json', '**/*.accesswidener'] }
        String adapter = adapterRoot(target) + '/main'
        if (TargetCatalog.usesRenderSubpasses(target)) {
            result.main.java << [path: adapter + '/java', excludes: [PACKAGE + 'command/CommandPlatform.java', PACKAGE + 'ClientEvents.java', PACKAGE + 'render/WindowRenderPass.java',
                    PACKAGE + 'mixin/DebugProfileCompatibilityMixin.java']]
            result.main.java << [path: "adapters/neoforge/${target.minecraft}/src/main/java".toString()]
        } else {
            result.main.java << [path: adapter + '/java']
        }
        result.main.resources << [path: adapter + '/resources']

        // The shader pipeline classes share the mod's render package.
        result.main.java << [path: "libraries/fabric/src/${target.renderer}/java".toString()]
        if (textureFormat) {
            List<String> sharedLoader = loaderServices + [PACKAGE + 'CbbgClient.java', PACKAGE + 'ClientEvents.java']
            if (!validationTextures) {
                sharedLoader << PACKAGE + 'render/NeoForgeHudText.java'
            }
            result.main.java << [path: EXISTING_ADAPTER + '/main/java', includes: sharedLoader]
            result.main.java << [path: "libraries/fabric/src/${owner.minecraft}/java".toString()]
        } else if (target.renderer == 'gl3') {
            result.main.java << [path: EXISTING_ADAPTER + '/main/java', includes: [PACKAGE + 'command/CommandPlatform.java']]
            result.main.java << [path: 'adapters/neoforge/1.21.11/src/main/java',
                                 includes: [PACKAGE + 'render/NeoForgeHudText.java']]
        } else if (nativeGpuFormat) {
            result.main.java << [path: EXISTING_ADAPTER + '/main/java', includes: loaderServices]
        } else {
            result.main.java << [path: "libraries/fabric/src/${TargetCatalog.renderPearlPipelineSources(owner)}/java".toString()]
        }
        result
    }
}
