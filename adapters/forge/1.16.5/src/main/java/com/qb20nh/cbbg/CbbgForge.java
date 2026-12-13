package com.qb20nh.cbbg;

import com.qb20nh.cbbg.config.CbbgConfig;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.ExtensionPoint;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.fml.network.FMLNetworkConstants;
import org.apache.commons.lang3.tuple.Pair;

@org.jspecify.annotations.NullMarked
@Mod("cbbg")
public final class CbbgForge {
  public CbbgForge() {
    ModLoadingContext.get()
        .registerExtensionPoint(
            ExtensionPoint.DISPLAYTEST,
            () -> Pair.of(() -> FMLNetworkConstants.IGNORESERVERONLY, (remote, server) -> true));
    if (FMLEnvironment.dist == Dist.CLIENT) {
      CbbgConfig.configure(
          FMLPaths.CONFIGDIR.get().resolve("cbbg.json"),
          (message, failure) -> Logger.getLogger("cbbg").log(Level.WARNING, message, failure));
      CbbgConfig.get();
    }
  }
}
