package com.qb20nh.cbbg.render;

import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.config.CbbgConfig.PixelFormat;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.client.shader.Framebuffer;
import org.lwjgl.opengl.GL11;

/** Game-object ownership stays in the adapter, outside the shared GL2 allocator. */
public final class ForgeFramebuffers {
  private static final Set<Framebuffer> TARGETS =
      Collections.newSetFromMap(new WeakHashMap<Framebuffer, Boolean>());
  private static @org.jspecify.annotations.Nullable PixelFormat previous;

  private ForgeFramebuffers() {}

  /** Registers a game-owned framebuffer and updates its color storage on the render thread. */
  public static Framebuffer track(Framebuffer target) {
    TARGETS.add(target);
    refreshColor(target);
    return target;
  }

  /** Returns whether the adapter manages the target’s color storage. */
  public static boolean owns(Framebuffer target) {
    return TARGETS.contains(target);
  }

  /** Reads the effective color format for the current renderer and CBBG mode. */
  public static PixelFormat requestedFormat() {
    CbbgConfig config = CbbgConfig.get();
    return config.mode() == CbbgConfig.Mode.DISABLED ? PixelFormat.RGBA8 : config.pixelFormat();
  }

  /** Refreshes tracked targets when the client render loop changes format. */
  public static void tick(Framebuffer main) {
    boolean added = TARGETS.add(main);
    PixelFormat requested = requestedFormat();
    // The client render loop owns the cache and all framebuffer updates.
    // skipcq: JAVA-E1053
    if (previous == requested) {
      if (added) refreshColor(main);
      return;
    }
    previous = requested;
    for (Framebuffer target : TARGETS.toArray(new Framebuffer[0])) {
      refreshColor(target);
    }
  }

  public static void refreshColor(Framebuffer target) {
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
