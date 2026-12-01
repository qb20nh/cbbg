package com.qb20nh.cbbg;

import com.qb20nh.cbbg.config.CbbgConfig;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.fml.loading.FMLPaths;
import org.jspecify.annotations.NullMarked;

@Mod(Cbbg.MOD_ID)
@NullMarked
public final class CbbgForge {
  private static boolean needsConfigInitialization = true;

  public CbbgForge(FMLJavaModLoadingContext context) {
    initializeConfig();
    if (FMLEnvironment.dist == Dist.CLIENT) CbbgForgeClient.initialize(context);
  }

  static synchronized void initializeConfig() {
    if (!needsConfigInitialization) return;
    CbbgConfig.configure(FMLPaths.CONFIGDIR.get().resolve("cbbg.json"), Cbbg.LOGGER::warn);
    CbbgConfig.get();
    needsConfigInitialization = false;
  }
}
