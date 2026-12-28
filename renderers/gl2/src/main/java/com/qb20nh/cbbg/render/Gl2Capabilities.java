package com.qb20nh.cbbg.render;

/** Snapshot the current context once per framebuffer allocation or screenshot. */
final class Gl2Capabilities {
  final boolean core = Gl2Platform.capabilities().OpenGL30;
  final boolean arb = Gl2Platform.capabilities().GL_ARB_framebuffer_object;
  final boolean framebuffer = core || arb || Gl2Platform.capabilities().GL_EXT_framebuffer_object;
  final boolean splitBindings = core || arb || Gl2Platform.capabilities().GL_EXT_framebuffer_blit;
  final boolean floatTextures = core || Gl2Platform.capabilities().GL_ARB_texture_float;

  static boolean pixelBuffers() {
    return Gl2Platform.capabilities().OpenGL21
        || Gl2Platform.capabilities().GL_ARB_pixel_buffer_object;
  }
}
