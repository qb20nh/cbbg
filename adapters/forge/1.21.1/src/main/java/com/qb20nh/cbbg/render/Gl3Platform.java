package com.qb20nh.cbbg.render;

import org.jspecify.annotations.NullMarked;

@NullMarked
final class Gl3Platform {
  private Gl3Platform() {}

  static String shaderPackId() {
    return "mod:cbbg";
  }

  static boolean nativeSodiumBlit() {
    // Forge has no verified Sodium blit implementation on this target.
    return false;
  }
}
