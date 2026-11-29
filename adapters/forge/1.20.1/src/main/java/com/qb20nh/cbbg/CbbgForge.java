package com.qb20nh.cbbg;

import com.qb20nh.cbbg.config.CbbgConfig;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLPaths;
import org.jspecify.annotations.NullMarked;

@NullMarked
@Mod("cbbg")
public final class CbbgForge {
  private static boolean configInitialized = false;

  public CbbgForge() {
    initializeConfig();
    DistExecutor.safeRunWhenOn(Dist.CLIENT, () -> CbbgClient::initialize);
  }

  static synchronized void initializeConfig() {
    if (configInitialized) return;
    CbbgConfig.configure(
        FMLPaths.CONFIGDIR.get().resolve("cbbg.json"),
        (message, failure) -> Cbbg.LOGGER.warn(message, failure));
    CbbgConfig.get();
    configInitialized = true;
  }
}
