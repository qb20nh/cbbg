package com.qb20nh.cbbg.render;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;

final class Gl2Platform {
  private Gl2Platform() {}

  static GLCapabilities capabilities() {
    return GL.getCapabilities();
  }
}
