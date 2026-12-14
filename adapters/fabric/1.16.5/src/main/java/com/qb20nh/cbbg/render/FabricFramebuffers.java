package com.qb20nh.cbbg.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.config.CbbgConfig.PixelFormat;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import org.lwjgl.opengl.GL11;

/** Game-object ownership stays in the adapter, outside the shared GL2 allocator. */
public final class FabricFramebuffers {
  private static final Set<RenderTarget> TARGETS =
      Collections.newSetFromMap(new WeakHashMap<RenderTarget, Boolean>());
  private static @org.jspecify.annotations.Nullable PixelFormat previous;

  private FabricFramebuffers() {}

  /** Registers a game-owned framebuffer and updates its color storage on the render thread. */
  public static RenderTarget track(RenderTarget target) {
    TARGETS.add(target);
    refreshColor(target);
    return target;
  }

  /** Returns whether the adapter manages the target’s color storage. */
  public static boolean owns(RenderTarget target) {
    return TARGETS.contains(target);
  }

  /** Reads the effective color format for the current renderer and CBBG mode. */
  public static PixelFormat requestedFormat() {
    CbbgConfig config = CbbgConfig.get();
    return config.mode() == CbbgConfig.Mode.DISABLED ? PixelFormat.RGBA8 : config.pixelFormat();
  }

  /** Refreshes tracked targets when the client render loop changes format. */
  public static void tick(RenderTarget main) {
    boolean added = TARGETS.add(main);
    PixelFormat requested = requestedFormat();
    // The client render loop owns the cache and all framebuffer updates.
    // skipcq: JAVA-E1053
    if (previous == requested) {
      if (added) refreshColor(main);
      return;
    }
    previous = requested;
    for (RenderTarget target : TARGETS.toArray(new RenderTarget[0])) {
      refreshColor(target);
    }
  }

  public static void refreshColor(RenderTarget target) {
    if (target.frameBufferId < 0 || target.getColorTextureId() < 0) return;
    int texture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
    try {
      // Only color storage changes; framebuffer/depth objects and caller state stay intact.
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, target.getColorTextureId());
      Gl2Framebuffers.allocateColor(
          requestedFormat(),
          GL11.GL_RGBA8,
          format ->
              GL11.glTexImage2D(
                  GL11.GL_TEXTURE_2D,
                  0,
                  format,
                  target.width,
                  target.height,
                  0,
                  GL11.GL_RGBA,
                  GL11.GL_UNSIGNED_BYTE,
                  (ByteBuffer) null));
    } finally {
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
    }
  }
}
