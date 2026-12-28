package com.qb20nh.cbbg.compat;

import java.lang.reflect.Method;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Queried from the game loop after Forge initialization, never during FBO allocation. */
public final class AngelicaCompat {
  private static boolean loaded;
  private static Method instance;
  private static Method active;
  private static boolean warned;

  private AngelicaCompat() {}

  public static void initialize(boolean present) {
    loaded = present;
  }

  public static boolean isShaderPackActive() {
    if (!loaded) return false;
    try {
      // Only the client render loop resolves and calls these methods.
      // skipcq: JAVA-E1053
      if (instance == null) {
        Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
        Method getInstance = api.getMethod("getInstance");
        Method isActive = api.getMethod("isShaderPackInUse");
        instance = getInstance;
        active = isActive;
      }
      Object result = active.invoke(instance.invoke(null));
      if (result instanceof Boolean) return (Boolean) result;
      throw new IllegalStateException("Angelica returned an unknown shader state");
    } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
      // Java initializes this render-thread flag to false.
      // skipcq: JAVA-W1060
      if (!warned) {
        warned = true;
        Logger.getLogger("cbbg")
            .log(
                Level.WARNING,
                "Cannot query Angelica shader state; suppressing CBBG without changing settings",
                failure);
      }
      return true;
    }
  }
}
