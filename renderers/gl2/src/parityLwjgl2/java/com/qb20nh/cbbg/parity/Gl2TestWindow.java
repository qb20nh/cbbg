package com.qb20nh.cbbg.parity;

import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.DisplayMode;
import org.lwjgl.opengl.GLContext;

final class Gl2TestWindow {
  private Gl2TestWindow() {}

  static void open() throws Exception {
    Display.setDisplayMode(new DisplayMode(64, 64));
    Display.create();
  }

  static boolean supportsFramebuffers() {
    return GLContext.getCapabilities().OpenGL30;
  }

  static void close() {
    Display.destroy();
  }
}
