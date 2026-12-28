package com.qb20nh.cbbg.parity;

import com.mojang.blaze3d.platform.GlStateManager;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

/** Exercises the packaged dither pipeline across actual window and world transitions. */
@NullMarked
final class ClassicOpenGlLifecycle {
  private enum Stage {
    INITIAL,
    RESIZED,
    FULLSCREEN,
    WINDOWED,
    RELOADED,
    LEFT,
    REJOINED
  }

  private static final int FRAMES = 6;
  private final int width;
  private final int height;
  private final String worldName;
  private final LongSupplier presentations;
  private Stage stage = Stage.INITIAL;
  private long baseline;
  private @Nullable CompletableFuture<Void> reload;

  ClassicOpenGlLifecycle(Minecraft client, String worldName, LongSupplier presentations) {
    width = client.getWindow().getWidth();
    height = client.getWindow().getHeight();
    this.worldName = worldName;
    this.presentations = presentations;
    baseline = presentations.getAsLong();
  }

  boolean tick(Minecraft client) throws Exception {
    long current = presentations.getAsLong();
    if (!ready(client)) {
      baseline = current;
      return false;
    }
    long draws = current - baseline;
    if (draws < FRAMES) return false;
    checkTarget(client);
    var window = client.getWindow();
    String name = stage.name().toLowerCase(Locale.ROOT);
    try (var image = Screenshot.takeScreenshot(client.getMainRenderTarget())) {
      image.writeToFile(
          Path.of(client.gameDirectory.getPath(), "opengl-lifecycle-" + name + ".png"));
    }
    System.out.println(
        "CBBG_CLASSIC_OPENGL_LIFECYCLE stage="
            + name
            + " size="
            + window.getWidth()
            + "x"
            + window.getHeight()
            + " fullscreen="
            + window.isFullscreen()
            + " world="
            + (client.level != null)
            + " draws="
            + draws);
    baseline = presentations.getAsLong();
    switch (stage) {
      case INITIAL -> {
        GLFW.glfwSetWindowSize(window.getWindow(), width - 64, height - 48);
        stage = Stage.RESIZED;
      }
      case RESIZED -> {
        window.toggleFullScreen();
        stage = Stage.FULLSCREEN;
      }
      case FULLSCREEN -> {
        window.toggleFullScreen();
        stage = Stage.WINDOWED;
      }
      case WINDOWED -> {
        GLFW.glfwSetWindowSize(window.getWindow(), width, height);
        reload = client.reloadResourcePacks();
        stage = Stage.RELOADED;
      }
      case RELOADED -> {
        Objects.requireNonNull(client.level).disconnect();
        client.clearLevel();
        client.setScreen(new TitleScreen());
        stage = Stage.LEFT;
      }
      case LEFT -> {
        ClassicSmokeApi.load(
            client, (TitleScreen) Objects.requireNonNull(client.screen), worldName);
        stage = Stage.REJOINED;
      }
      case REJOINED -> {
        return true;
      }
    }
    return false;
  }

  private boolean ready(Minecraft client) {
    if (!windowMatchesStage(client)) return false;
    if (stage == Stage.RELOADED) {
      var pending = Objects.requireNonNull(reload);
      if (!pending.isDone() || client.getOverlay() != null) return false;
      pending.join();
    }
    if (stage == Stage.LEFT) {
      return client.level == null
          && client.getSingleplayerServer() == null
          && client.screen instanceof TitleScreen;
    }
    return client.level != null && client.player != null && client.screen == null;
  }

  private boolean windowMatchesStage(Minecraft client) {
    var window = client.getWindow();
    long monitor = GLFW.glfwGetWindowMonitor(window.getWindow());
    if (stage == Stage.FULLSCREEN) {
      if (!window.isFullscreen() || monitor == 0L) return false;
      var mode = GLFW.glfwGetVideoMode(monitor);
      return mode != null
          && window.getWidth() == mode.width()
          && window.getHeight() == mode.height();
    }
    boolean small = stage == Stage.RESIZED || stage == Stage.WINDOWED;
    return !window.isFullscreen()
        && monitor == 0L
        && window.getWidth() == (small ? width - 64 : width)
        && window.getHeight() == (small ? height - 48 : height);
  }

  static void checkTarget(Minecraft client) {
    var target = client.getMainRenderTarget();
    var window = client.getWindow();
    if (target.width != window.getWidth()
        || target.height != window.getHeight()
        || !GL30.glIsFramebuffer(target.frameBufferId)
        || !GL11.glIsTexture(target.getColorTextureId())) {
      throw new AssertionError("OpenGL lifecycle lost its live window-sized framebuffer");
    }
    int texture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
    GlStateManager._bindTexture(target.getColorTextureId());
    try {
      if (GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT)
          != GL30.GL_RGBA16F) {
        throw new AssertionError("OpenGL lifecycle did not retain RGBA16F");
      }
    } finally {
      GlStateManager._bindTexture(texture);
    }
    int previous = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
    GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, target.frameBufferId);
    try {
      if (GL30.glCheckFramebufferStatus(GL30.GL_READ_FRAMEBUFFER) != GL30.GL_FRAMEBUFFER_COMPLETE
          || GL30.glGetFramebufferAttachmentParameteri(
                  GL30.GL_READ_FRAMEBUFFER,
                  GL30.GL_COLOR_ATTACHMENT0,
                  GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME)
              != target.getColorTextureId()) {
        throw new AssertionError("OpenGL lifecycle framebuffer lost its color attachment");
      }
    } finally {
      GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previous);
    }
  }
}
