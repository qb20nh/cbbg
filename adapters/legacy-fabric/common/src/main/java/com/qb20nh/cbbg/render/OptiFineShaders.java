package com.qb20nh.cbbg.render;

import java.lang.reflect.Method;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.fabricmc.loader.api.FabricLoader;

final class OptiFineShaders {
  private static final boolean INSTALLED = FabricLoader.getInstance().isModLoaded("optifabric");
  private static final Object[] NO_ARGUMENTS = {};
  private static Method query;
  private static boolean unavailable = false;

  private OptiFineShaders() {}

  static boolean isInstalled() {
    return INSTALLED;
  }

  static boolean isActive() {
    if (!INSTALLED) return false;
    if (unavailable) return true;
    try {
      // Lookups and invocations occur only in the client render loop.
      // skipcq: JAVA-E1053
      if (query == null) query = Class.forName("Config").getMethod("isShaders");
      Object state = query.invoke(null, NO_ARGUMENTS);
      if (state instanceof Boolean) return (Boolean) state;
      throw new ReflectiveOperationException("Unexpected OptiFine shader state");
    } catch (ReflectiveOperationException | LinkageError failure) {
      unavailable = true;
      Logger.getLogger("cbbg")
          .log(Level.WARNING, "Could not read OptiFine shader state; suspending CBBG.", failure);
      return true;
    }
  }
}
