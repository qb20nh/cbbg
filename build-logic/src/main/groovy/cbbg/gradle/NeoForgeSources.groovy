package cbbg.gradle

final class NeoForgeSources {
    private static final String PACKAGE = 'com/qb20nh/cbbg/'
    private static final String EXISTING_ADAPTER = 'adapters/neoforge/26.3/src'

    private NeoForgeSources() {}

    static String librarySourceRoot() {
        EXISTING_ADAPTER + '/library'
    }

    static String mixinConfig(Map target) {
        target.minecraft == '26.2' ? 'cbbg.mixins.json' : 'cbbg.renderpearl.mixins.json'
    }

    static Map layout(Map target, Map fabric) {
        boolean nativeGpuFormat = target.renderer == 'blaze-gpu-format'
        Map result = FabricSources.layout(fabric, fabric)
        List<String> loaderServices = ['command/CommandPlatform.java', 'platform/LoaderPlatform.java']
                .collect { PACKAGE + it }
        List<String> excluded = ['CbbgEarlyInit', 'CbbgLanguageAdapter',
                                 'compat/modmenu/CbbgModMenuApi', 'compat/sodium/CbbgSodiumConfig',
                                 'render/HudPlatform', 'render/WindowRenderPass',
                                 'mixin/DebugScreenEntriesMixin',
                                 nativeGpuFormat ? 'CbbgFabricClient' : 'CbbgClient']
                .collect { PACKAGE + it + '.java' } + loaderServices
        result.main.java.each { it.excludes += excluded }
        result.main.resources.each { it.excludes += ['fabric.mod.json', '**/*.accesswidener'] }
        String adapter = "adapters/neoforge/${target.minecraft}/src/main"
        result.main.java << [path: adapter + '/java']
        result.main.resources << [path: adapter + '/resources']

        // The shader pipeline classes share the mod's render package.
        result.main.java << [path: "libraries/fabric/src/${target.renderer}/java".toString()]
        if (nativeGpuFormat) {
            result.main.java << [path: EXISTING_ADAPTER + '/main/java', includes: loaderServices]
        } else {
            result.main.java << [path: 'libraries/fabric/src/renderpearl-single-pass/java']
        }
        result
    }
}
