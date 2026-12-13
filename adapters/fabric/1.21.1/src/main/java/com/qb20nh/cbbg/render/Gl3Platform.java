package com.qb20nh.cbbg.render;

import net.caffeinemc.mods.sodium.client.compatibility.workarounds.Workarounds;
import org.jspecify.annotations.NullMarked;

@NullMarked
final class Gl3Platform {
  private Gl3Platform() {}

  static String shaderPackId() {
    return "cbbg_lib";
  }

  static boolean nativeSodiumBlit() {
    try {
      return !Workarounds.isWorkaroundEnabled(
          Workarounds.Reference.INTEL_FRAMEBUFFER_BLIT_CRASH_WHEN_UNFOCUSED);
    } catch (LinkageError unavailable) {
      return false;
    }
  }
}
