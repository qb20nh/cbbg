-include ../fabric-classic/proguard-release.pro

# Forge discovers the annotated entrypoint and instantiates it reflectively.
-keep @net.minecraftforge.fml.common.Mod class com.qb20nh.cbbg.CbbgForge { public <init>(); }
