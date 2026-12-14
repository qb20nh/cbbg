package com.qb20nh.cbbg.gametest;

import java.lang.reflect.Field;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.Screen;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@NullMarked
final class ReleaseClient {
  private static final String CONTROLLER = "com.qb20nh.cbbg.render.DitherController";
  private static final String SETTINGS = "com.qb20nh.cbbg.config.gui.CbbgConfigScreen";

  private ReleaseClient() {}

  static void checkArtifactAndBackend(ClientGameTestContext context) {
    var loader = FabricLoader.getInstance();
    var version = loader.getModContainer("cbbg").orElseThrow().getMetadata().getVersion();
    if (!version.getFriendlyString().contains("mc26.4")
        || loader.isModLoaded("sodium")
            != "sodium".equals(System.getProperty("cbbg.test.compat"))) {
      throw new AssertionError("Unexpected packaged mod or Sodium profile");
    }
    ReleaseGraphics.check(context);
  }

  static Field presentationCounter() {
    try {
      var field =
          Class.forName(ReleaseMapping.className(CONTROLLER))
              .getDeclaredField(ReleaseMapping.memberName(CONTROLLER, "long presentations"));
      field.setAccessible(true);
      return field;
    } catch (ReflectiveOperationException failure) {
      throw new LinkageError("Missing presentation counter", failure);
    }
  }

  static Screen settings(@Nullable Screen parent) {
    try {
      return Class.forName(ReleaseMapping.className(SETTINGS))
          .asSubclass(Screen.class)
          .getDeclaredConstructor(Screen.class)
          .newInstance(parent);
    } catch (ReflectiveOperationException failure) {
      throw new LinkageError("Cannot open CBBG settings", failure);
    }
  }
}
