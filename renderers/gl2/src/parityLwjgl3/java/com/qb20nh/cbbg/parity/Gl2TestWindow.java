package com.qb20nh.cbbg.parity;

import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;

final class Gl2TestWindow {
  private Gl2TestWindow() {}

  private static long window;

  static void open() {
    if (!GLFW.glfwInit()) throw new IllegalStateException("GLFW initialization failed");
    GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
    window = GLFW.glfwCreateWindow(64, 64, "CBBG GL2 parity", 0, 0);
    if (window == 0) {
      GLFW.glfwTerminate();
      throw new IllegalStateException("Could not create a parity window");
    }
    GLFW.glfwMakeContextCurrent(window);
    GL.createCapabilities();
  }

  static boolean supportsFramebuffers() {
    return GL.getCapabilities().OpenGL30;
  }

  static void close() {
    GL.setCapabilities(null);
    GLFW.glfwDestroyWindow(window);
    GLFW.glfwTerminate();
  }
}
