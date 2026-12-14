-include ../legacy-fabric/proguard-release.pro

# Legacy Forge discovers these classes through metadata, annotations and reflection.
-keep class com.qb20nh.cbbg.loading.CbbgLoadingPlugin { *; }
-keep class com.qb20nh.cbbg.loading.LegacyLoadingPlugin { public <methods>; }
-keep class com.qb20nh.cbbg.CbbgForge {
    public <init>();
    @net.minecraftforge.fml.common.Mod$EventHandler <methods>;
    @cpw.mods.fml.common.Mod$EventHandler <methods>;
}
-keep class com.qb20nh.cbbg.config.gui.ForgeConfigFactory { public <init>(); }
-keepclassmembers class com.qb20nh.cbbg.config.gui.ForgeConfigScreen$*Entry {
    public <init>(...);
}

# Forge 1.7.10 constructs the screen returned by IModGuiFactory reflectively.
-keepclassmembers class com.qb20nh.cbbg.config.gui.ForgeConfigScreen {
    public <init>(net.minecraft.client.gui.GuiScreen);
}
