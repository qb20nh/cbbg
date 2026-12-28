package com.qb20nh.cbbg.render;

import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.GLContext;

final class Gl2Platform {
  private Gl2Platform() {}

  static ContextCapabilities capabilities() {
    return GLContext.getCapabilities();
  }
}
