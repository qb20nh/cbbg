package com.qb20nh.cbbg.render;

import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.config.CbbgConfig.PixelFormat;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.shader.Framebuffer;
import org.jspecify.annotations.Nullable;

/** Game-object ownership stays in the adapter, outside the shared GL2 allocator. */
public final class ForgeFramebuffers {
  private static final Set<Framebuffer> TARGETS =
      Collections.newSetFromMap(new WeakHashMap<Framebuffer, Boolean>());
  private static @Nullable PixelFormat previous;

  private static boolean mainFallback;
  private static boolean opaqueMain;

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
      if (added || (mainFallback && opaqueMain != ForgeDither.allowsPackedMain())) {
        refreshColor(main);
      }
      return;
    }
    previous = requested;
    for (Framebuffer target : TARGETS.toArray(new Framebuffer[0])) {
      refreshColor(target);
    }
  }

  public static void refreshColor(Framebuffer target) {
    if (target.frameBufferId <= 0 || target.getColorTextureId() <= 0) return;
    boolean isMain = target == Minecraft.getInstance().getMainRenderTarget();
    boolean enabled = requestedFormat() != PixelFormat.RGBA8;
    if (isMain) opaqueMain = enabled && ForgeDither.allowsPackedMain();
    ForgeGl2Color selected =
        ForgeGl2Color.allocate(
            target.frameBufferId,
            target.getColorTextureId(),
            target.width,
            target.height,
            enabled,
            isMain && opaqueMain);
    if (isMain) {
      mainFallback = enabled && selected != ForgeGl2Color.RGBA16F;
      ForgeDither.RENDERER.mainFormat(selected, enabled);
    }
  }
}
