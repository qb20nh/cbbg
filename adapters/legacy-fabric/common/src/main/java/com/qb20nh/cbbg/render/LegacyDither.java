package com.qb20nh.cbbg.render;

import com.mojang.blaze3d.platform.GLX;
import com.qb20nh.cbbg.LegacyNotifications;
import net.fabricmc.loader.api.FabricLoader;

/** Legacy Fabric services for the shared GL2 presentation lifecycle. */
public final class LegacyDither {
  private static final Gl2Dither RENDERER =
      new Gl2Dither(
          FabricLoader.getInstance().getGameDir().resolve(".cbbg"),
          LegacyTextureState::active,
          LegacyTextureState::bind,
          LegacyNotifications::generation);
  private static boolean suppressed = OptiFineShaders.isInstalled();

  private LegacyDither() {}

  /** Returns the renderer shared by world presentation and screenshot readback. */
  public static Gl2Dither renderer() {
    return RENDERER;
  }

  /** Refreshes framebuffer support and shader ownership before the client draws a frame. */
  public static void updateSuppression() {
    suppressed = !GLX.supportsFbo() || OptiFineShaders.isActive();
    RENDERER.setSuppressed(suppressed);
  }

  /** Reports whether the current render loop delegates presentation to Minecraft. */
  public static boolean isSuppressed() {
    return suppressed;
  }

  /** Advances the dither renderer once from the client render loop. */
  public static void tick() {
    RENDERER.tick();
  }

  /** Applies current noise settings through the verified cache. */
  public static void reload() {
    RENDERER.reload();
  }

  /** Regenerates frames for the currently selected noise parameters. */
  public static void regenerate() {
    RENDERER.regenerate();
  }

  /** Applies the current dither settings to the supplied game draw. */
  public static void present(int width, Runnable draw) {
    RENDERER.present(width, draw);
  }

  /** Reports whether the renderer has finished uploading the requested noise. */
  public static boolean isReady() {
    return RENDERER.isReady();
  }

  /** Reports a preparation or shader failure in the shared renderer. */
  public static boolean hasFailed() {
    return RENDERER.hasFailed();
  }

  /** Returns the renderer’s current noise batch, or {@code null} before upload. */
  public static Gl2NoiseTextures textures() {
    return RENDERER.textures();
  }

  /** Counts completed draws with the CBBG shader applied. */
  public static long presentations() {
    return RENDERER.presentations();
  }

  /** Invalidates only the shader program after Minecraft reloads resources. */
  public static void resourcesReloaded() {
    RENDERER.resourcesReloaded();
  }

  /** Releases the dither renderer from the client shutdown callback. */
  public static void close() {
    RENDERER.close();
  }
}
