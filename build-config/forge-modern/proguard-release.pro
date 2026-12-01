-include ../proguard-release.pro

# Forge discovers and constructs its entrypoint from runtime metadata.
-keep @net.minecraftforge.fml.common.Mod class com.qb20nh.cbbg.CbbgForge {
    public <init>(net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext);
}

# Keep local-variable type annotation slots valid in Java 25 class files.
-optimizations !code/allocation/variable,!code/removal/variable
