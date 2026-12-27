package com.qb20nh.cbbg.render;

import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.config.CbbgConfig.PixelFormat;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.shader.Framebuffer;
import org.jspecify.annotations.Nullable;

/** Only main and vanilla post-processing targets are owned; mod-created targets remain vanilla. */
public final class ForgeFramebuffers {
  private static final Set<Framebuffer> TARGETS =
      Collections.newSetFromMap(new WeakHashMap<Framebuffer, Boolean>());
  private static @Nullable PixelFormat previous;
  private static boolean suppressed;

  private ForgeFramebuffers() {}

  public static Framebuffer trackMain(Framebuffer target) {
    // Minecraft assigns its main field only after this constructor hook returns.
    previous = requestedFormat();
    TARGETS.add(target);
    refreshColor(target, true);
    return target;
  }

  public static Framebuffer track(Framebuffer target) {
    TARGETS.add(target);
    refreshColor(target, false);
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
      if (ForgeDither.RENDERER.needsMainRefresh()) {
        refreshColor(Minecraft.getMinecraft().getFramebuffer(), true);
      }
      return;
    }
    previous = requested;
    for (Framebuffer target : TARGETS.toArray(new Framebuffer[0])) {
      refreshColor(target);
    }
  }

  public static void refreshColor(Framebuffer target) {
    refreshColor(target, target == Minecraft.getMinecraft().getFramebuffer());
  }

  private static void refreshColor(Framebuffer target, boolean main) {
    if (target.framebufferObject <= 0 || target.framebufferTexture <= 0) return;
    ForgeDither.RENDERER.allocateColor(
        target.framebufferObject,
        target.framebufferTexture,
        target.framebufferTextureWidth,
        target.framebufferTextureHeight,
        requestedFormat() != PixelFormat.RGBA8,
        main);
  }
}
