-include ../legacy-fabric/proguard-release.pro

# Forge 1.12.2 discovers these classes through metadata, annotations and reflection.
-keep class com.qb20nh.cbbg.loading.CbbgLoadingPlugin { *; }
-keep class com.qb20nh.cbbg.CbbgForge {
    public <init>();
    @net.minecraftforge.fml.common.Mod$EventHandler <methods>;
}
-keep class com.qb20nh.cbbg.config.gui.ForgeConfigFactory { public <init>(); }
-keepclassmembers class com.qb20nh.cbbg.config.gui.ForgeConfigScreen$*Entry {
    public <init>(...);
}
