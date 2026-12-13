-include ../fabric-classic/proguard-release.pro

# Forge discovers the annotated entrypoint and instantiates it reflectively.
-keep @net.minecraftforge.fml.common.Mod class com.qb20nh.cbbg.CbbgForge { public <init>(); }

# Forge 36 loads the client event subscriber and discovers its handlers by annotation.
-keep @net.minecraftforge.fml.common.Mod$EventBusSubscriber class com.qb20nh.cbbg.render.ForgeDither {
    @net.minecraftforge.eventbus.api.SubscribeEvent <methods>;
}
-keepclassmembers enum com.qb20nh.cbbg.config.CbbgConfig$Mode {
    public static **[] values();
}
