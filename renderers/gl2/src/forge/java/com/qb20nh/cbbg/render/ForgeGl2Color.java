package com.qb20nh.cbbg.render;

import java.nio.ByteBuffer;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;

/** Storage for a Forge framebuffer whose color texture and depth buffer are already attached. */
enum ForgeGl2Color {
  RGBA16F(GL30.GL_RGBA16F),
  RGB10_A2(GL11.GL_RGB10_A2),
  RGBA8(GL11.GL_RGBA8),
  UNAVAILABLE(0);

  private static final Logger LOGGER = Logger.getLogger("cbbg");
  private final int internalFormat;

  ForgeGl2Color(int internalFormat) {
    this.internalFormat = internalFormat;
  }

  static ForgeGl2Color select(
      boolean enabled, boolean opaqueMain, Predicate<ForgeGl2Color> complete) {
    if (enabled && complete.test(RGBA16F)) return RGBA16F;
    if (enabled && opaqueMain && complete.test(RGB10_A2)) return RGB10_A2;
    return complete.test(RGBA8) ? RGBA8 : UNAVAILABLE;
  }

  static ForgeGl2Color allocate(
      int framebuffer, int texture, int width, int height, boolean enabled, boolean opaqueMain) {
    Gl2Capabilities caps = new Gl2Capabilities();
    if (!caps.framebuffer || framebuffer <= 0 || texture <= 0) return UNAVAILABLE;
    // An error from an earlier draw must not disqualify an otherwise valid format.
    int priorError = GL11.glGetError();
    if (priorError != GL11.GL_NO_ERROR)
      LOGGER.warning("GL error before framebuffer allocation: " + priorError);
    int draw = GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING);
    int read = caps.splitBindings ? GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING) : draw;
    int binding = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
    int unpack =
        Gl2Capabilities.pixelBuffers() ? GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING) : 0;
    try {
      Gl2Framebuffers.bind(caps, GL30.GL_FRAMEBUFFER, framebuffer);
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
      if (unpack != 0) GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
      ForgeGl2Color selected =
          select(enabled, opaqueMain, format -> format.complete(caps, width, height));
      String target = "Forge GL2 framebuffer " + framebuffer + " (" + width + "x" + height + ")";
      if (selected == UNAVAILABLE) LOGGER.severe(target + " has no complete color format");
      else LOGGER.info(target + " selected " + selected);
      return selected;
    } finally {
      if (unpack != 0) GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, unpack);
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, binding);
      if (caps.splitBindings) {
        Gl2Framebuffers.bind(caps, GL30.GL_READ_FRAMEBUFFER, read);
        Gl2Framebuffers.bind(caps, GL30.GL_DRAW_FRAMEBUFFER, draw);
      } else {
        Gl2Framebuffers.bind(caps, GL30.GL_FRAMEBUFFER, draw);
      }
    }
  }

  private boolean complete(Gl2Capabilities caps, int width, int height) {
    if (this == RGBA16F && !caps.floatTextures) return false;
    try {
      GL11.glTexImage2D(
          GL11.GL_TEXTURE_2D,
          0,
          internalFormat,
          width,
          height,
          0,
          GL11.GL_RGBA,
          GL11.GL_UNSIGNED_BYTE,
          (ByteBuffer) null);
      // A rejected allocation may leave the previous complete image attached.
      int status = Gl2Framebuffers.status(caps);
      int stored =
          GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT);
      int error = GL11.glGetError();
      if (status == GL30.GL_FRAMEBUFFER_COMPLETE
          && stored == internalFormat
          && error == GL11.GL_NO_ERROR) {
        return true;
      }
      LOGGER.warning(
          this + " rejected (FBO " + status + ", stored " + stored + ", GL " + error + ")");
    } catch (RuntimeException failure) {
      LOGGER.log(Level.WARNING, this + " allocation failed", failure);
    }
    return false;
  }
}
