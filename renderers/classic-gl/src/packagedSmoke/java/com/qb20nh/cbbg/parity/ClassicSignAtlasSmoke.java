package com.qb20nh.cbbg.parity;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.NullMarked;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

/** Exercises ImmediatelyFast's own sign-text framebuffer and registered color texture. */
@NullMarked
final class ClassicSignAtlasSmoke implements AutoCloseable {
  private final Minecraft client;
  private final RenderTarget atlas;
  private final ResourceLocation textureId;

  ClassicSignAtlasSmoke(Minecraft client) throws ReflectiveOperationException {
    this.client = client;
    Class<?> type =
        Class.forName(
            "net.raphimc.immediatelyfast.feature.sign_text_buffering.SignAtlasFramebuffer");
    var getTextureId = type.getMethod("getTextureId");
    atlas = (RenderTarget) type.getConstructor().newInstance();
    textureId = (ResourceLocation) Objects.requireNonNull(getTextureId.invoke(atlas));
  }

  void resizeAndCheck(int width, int height) {
    atlas.resize(width, height, Minecraft.ON_OSX);
    if (atlas.width != width || atlas.height != height) {
      throw new AssertionError("ImmediatelyFast atlas did not resize to " + width + "x" + height);
    }
    check();
  }

  void check() {
    int texture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
    int read = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
    int draw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
    boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
    try {
      GlStateManager._bindTexture(atlas.getColorTextureId());
      int format =
          GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT);
      if (format != GL11.GL_RGBA8
          || atlas.getDepthTextureId() != -1
          || client.getTextureManager().getTexture(textureId).getId()
              != atlas.getColorTextureId()) {
        throw new AssertionError("ImmediatelyFast atlas format, depth or texture handle changed");
      }
      GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, atlas.frameBufferId);
      if (GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) != GL30.GL_FRAMEBUFFER_COMPLETE) {
        throw new AssertionError("ImmediatelyFast atlas framebuffer is incomplete");
      }
      GL11.glDisable(GL11.GL_SCISSOR_TEST);
      // Red is below half an 8-bit step. The other values lie on exact 8-bit steps.
      GL30.glClearBufferfv(GL11.GL_COLOR, 0, new float[] {1f / 1024f, 128f / 255f, 1f, 64f / 255f});
      float[] pixel = new float[4];
      GL11.glReadPixels(0, 0, 1, 1, GL11.GL_RGBA, GL11.GL_FLOAT, pixel);
      float[] expected = {0f, 128f / 255f, 1f, 64f / 255f};
      for (int channel = 0; channel < 4; channel++) {
        if (Math.abs(pixel[channel] - expected[channel]) > 0.00001f) {
          throw new AssertionError("ImmediatelyFast atlas pixel changed at channel " + channel);
        }
      }
    } finally {
      if (scissor) GL11.glEnable(GL11.GL_SCISSOR_TEST);
      GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, read);
      GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, draw);
      GlStateManager._bindTexture(texture);
    }
  }

  @Override
  public void close() throws Exception {
    int framebuffer = atlas.frameBufferId;
    int texture = atlas.getColorTextureId();
    try {
      ((AutoCloseable) atlas).close();
    } finally {
      client.getTextureManager().release(textureId);
    }
    if (GL11.glIsTexture(texture) || GL30.glIsFramebuffer(framebuffer)) {
      throw new AssertionError("ImmediatelyFast sign atlas leaked GPU storage");
    }
  }
}
