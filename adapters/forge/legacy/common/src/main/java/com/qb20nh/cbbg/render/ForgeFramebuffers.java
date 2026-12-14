package com.qb20nh.cbbg.render;

import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.config.CbbgConfig.PixelFormat;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.client.shader.Framebuffer;
import org.lwjgl.opengl.GL11;

/** Only main and vanilla post-processing targets are owned; mod-created targets remain vanilla. */
public final class ForgeFramebuffers {
  private static final Set<Framebuffer> TARGETS =
      Collections.newSetFromMap(new WeakHashMap<Framebuffer, Boolean>());
  private static PixelFormat previous;
  private static boolean suppressed;

  private ForgeFramebuffers() {}

  public static Framebuffer track(Framebuffer target) {
    TARGETS.add(target);
    refreshColor(target);
    return target;
  }

  public static boolean owns(Framebuffer target) {
    return TARGETS.contains(target);
  }

  public static void setSuppressed(boolean value) {
    suppressed = value;
  }

  public static PixelFormat requestedFormat() {
    CbbgConfig config = CbbgConfig.get();
    return suppressed || config.mode() == CbbgConfig.Mode.DISABLED
        ? PixelFormat.RGBA8
        : config.pixelFormat();
  }

  public static void tick() {
    PixelFormat requested = requestedFormat();
    // The client render loop owns both the format cache and the OpenGL targets.
    // skipcq: JAVA-E1053
    if (previous == requested) return;
    previous = requested;
    for (Framebuffer target : TARGETS.toArray(new Framebuffer[0])) {
      refreshColor(target);
    }
  }

  private static void refreshColor(Framebuffer target) {
    if (target.framebufferObject < 0 || target.framebufferTexture < 0) return;
    int texture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
    try {
      // Precision changes only color storage. Keep attached objects and the
      // caller's independent read/draw bindings, depth and viewport intact.
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, target.framebufferTexture);
      Gl2Framebuffers.allocateColor(
          requestedFormat(),
          GL11.GL_RGBA8,
          format ->
              GL11.glTexImage2D(
                  GL11.GL_TEXTURE_2D,
                  0,
                  format,
                  target.framebufferTextureWidth,
                  target.framebufferTextureHeight,
                  0,
                  GL11.GL_RGBA,
                  GL11.GL_UNSIGNED_BYTE,
                  (ByteBuffer) null));
    } finally {
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
    }
  }
}
