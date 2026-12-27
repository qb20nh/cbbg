package com.qb20nh.cbbg.render;

import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.config.CbbgConfig.PixelFormat;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.client.shader.Framebuffer;
import org.jspecify.annotations.Nullable;

/** Only main and vanilla post-processing targets are owned; mod-created targets remain vanilla. */
public final class ForgeFramebuffers {
  private static final Set<Framebuffer> TARGETS =
      Collections.newSetFromMap(new WeakHashMap<Framebuffer, Boolean>());
  private static @Nullable PixelFormat previous;
  private static @Nullable Framebuffer main;
  private static boolean suppressed;

  private static boolean mainFallback;
  private static boolean opaqueMain;

  private ForgeFramebuffers() {}

  public static Framebuffer trackMain(Framebuffer target) {
    main = target;
    previous = requestedFormat();
    return track(target);
  }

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
    if (previous == requested) {
      if (main != null && mainFallback && opaqueMain != ForgeDither.allowsPackedMain()) {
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
    if (target.framebufferObject <= 0 || target.framebufferTexture <= 0) return;
    boolean isMain = target == main;
    boolean enabled = requestedFormat() != PixelFormat.RGBA8;
    if (isMain) opaqueMain = enabled && ForgeDither.allowsPackedMain();
    ForgeGl2Color selected =
        ForgeGl2Color.allocate(
            target.framebufferObject,
            target.framebufferTexture,
            target.framebufferTextureWidth,
            target.framebufferTextureHeight,
            enabled,
            isMain && opaqueMain);
    if (isMain) {
      mainFallback = enabled && selected != ForgeGl2Color.RGBA16F;
      ForgeDither.RENDERER.mainFormat(selected, enabled);
    }
  }
}
