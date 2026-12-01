package com.qb20nh.cbbg.parity;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.logging.LogUtils;
import com.qb20nh.cbbg.gametest.ReleaseMapping;
import java.lang.reflect.Field;
import java.util.Objects;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.slf4j.Logger;

@NullMarked
public final class NativeWindowSmoke {
  private static final Logger LOGGER = LogUtils.getLogger();
  private static final String CONTROLLER = "com.qb20nh.cbbg.render.DitherController";
  private static final String SETTINGS = "com.qb20nh.cbbg.config.gui.CbbgConfigScreen";
  private static final int DITHER_ADVANCES = 24;
  private static final int DISABLED_FRAMES = 12;

  private enum Stage {
    TITLE,
    SETTINGS,
    WORLD,
    ENABLED,
    WAIT_FOR_DISABLED,
    DISABLED,
    REENABLED,
    DONE
  }

  private final Class<?> settingsScreen = releaseClass(SETTINGS);
  private final Field shownFrame = shownFrameField();
  private final String expectedBackend = System.getProperty("cbbg.test.backend", "");
  private final Function<Screen, Screen> settingsFactory;
  private Stage stage = Stage.TITLE;
  private long renderedFrames;
  private long disabledStartFrame;
  private int lastShownFrame;
  private int ditherAdvances;
  private int ticks;

  public NativeWindowSmoke(Function<Screen, Screen> settingsFactory) {
    this.settingsFactory = settingsFactory;
  }

  public void tick() {
    if (stage != Stage.DONE && ++ticks > 2400) {
      throw new IllegalStateException("Timed out waiting for CBBG smoke stage " + stage);
    }
    var client = Minecraft.getInstance();
    switch (stage) {
      case TITLE -> openSettings(client);
      case SETTINGS -> openWorld(client);
      case WORLD -> startMeasuring(client);
      case ENABLED, REENABLED -> checkEnabled(client);
      case WAIT_FOR_DISABLED -> startDisabledMeasurement(client);
      case DISABLED -> checkDisabled(client);
      case DONE -> {}
    }
  }

  public void rendered() {
    renderedFrames++;
    if (stage != Stage.ENABLED && stage != Stage.DISABLED && stage != Stage.REENABLED) {
      return;
    }
    int frame = shownFrame();
    if (frame != lastShownFrame) {
      ditherAdvances++;
      lastShownFrame = frame;
    }
  }

  private void startDitherMeasurement(Stage next) {
    lastShownFrame = shownFrame();
    ditherAdvances = 0;
    stage = next;
  }

  private void openSettings(Minecraft client) {
    if (!(client.gui.screen() instanceof TitleScreen parent) || client.gui.overlay() != null) {
      return;
    }
    client.gui.setScreen(settingsFactory.apply(parent));
    stage = Stage.SETTINGS;
  }

  private void openWorld(Minecraft client) {
    if (!settingsScreen.isInstance(client.gui.screen())) {
      throw new IllegalStateException("NeoForge did not open CBBG settings");
    }
    LOGGER.info("CBBG_SMOKE_SETTINGS_OK");
    client.createWorldOpenFlows().openWorld("CbbgSmoke", () -> {});
    stage = Stage.WORLD;
  }

  private void startMeasuring(Minecraft client) {
    if (!inWorld(client)) {
      return;
    }
    var device = RenderSystem.getDevice().getDeviceInfo();
    var backend = device.backendName();
    if (!backend.equalsIgnoreCase(expectedBackend)) {
      throw new IllegalStateException("Expected " + expectedBackend + ", got " + backend);
    }
    LOGGER.info("CBBG_SMOKE_BACKEND {} ({})", backend, device.vendorName());
    startDitherMeasurement(Stage.ENABLED);
  }

  private void checkEnabled(Minecraft client) {
    if (!inWorld(client) || ditherAdvances < DITHER_ADVANCES) {
      return;
    }
    if (format(client) != GpuFormat.RGBA16_FLOAT) {
      throw new IllegalStateException("Expected the active CBBG target to use RGBA16_FLOAT");
    }
    if (stage == Stage.REENABLED) {
      LOGGER.info("CBBG_SMOKE_REENABLED_OK format=RGBA16_FLOAT ditherAdvances={}", ditherAdvances);
      stage = Stage.DONE;
      client.stop();
      return;
    }
    LOGGER.info("CBBG_SMOKE_WORLD_OK format=RGBA16_FLOAT ditherAdvances={}", ditherAdvances);
    sendMode(client, "disabled");
    stage = Stage.WAIT_FOR_DISABLED;
  }

  private void startDisabledMeasurement(Minecraft client) {
    if (!inWorld(client) || format(client) != GpuFormat.RGBA8_UNORM) {
      return;
    }
    disabledStartFrame = renderedFrames;
    startDitherMeasurement(Stage.DISABLED);
  }

  private void checkDisabled(Minecraft client) {
    if (!inWorld(client) || renderedFrames - disabledStartFrame < DISABLED_FRAMES) {
      return;
    }
    if (format(client) != GpuFormat.RGBA8_UNORM || ditherAdvances != 0) {
      throw new IllegalStateException("Disabled CBBG must keep RGBA8_UNORM and stop dithering");
    }
    LOGGER.info("CBBG_SMOKE_DISABLED_OK format=RGBA8_UNORM ditherAdvances=0");
    sendMode(client, "enabled");
    startDitherMeasurement(Stage.REENABLED);
  }

  private static void sendMode(Minecraft client, String mode) {
    Objects.requireNonNull(client.getConnection()).sendCommand("cbbg mode set " + mode);
  }

  private static boolean inWorld(Minecraft client) {
    return client.level != null && client.gui.screen() == null && client.gui.overlay() == null;
  }

  private static @Nullable GpuFormat format(Minecraft client) {
    return storageFormat(client.gameRenderer.mainRenderTarget().getColorTexture());
  }

  private static @Nullable GpuFormat storageFormat(@Nullable GpuTexture texture) {
    if (!(texture instanceof GlTexture glTexture)) {
      return texture == null ? null : texture.getFormat();
    }
    // The OpenGL allocation can override storage without changing the GpuTexture metadata.
    int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
    try {
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, glTexture.glId());
      return switch (GL11.glGetTexLevelParameteri(
          GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT)) {
        case GL30.GL_RGBA16F -> GpuFormat.RGBA16_FLOAT;
        case GL11.GL_RGBA8 -> GpuFormat.RGBA8_UNORM;
        default -> null;
      };
    } finally {
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous);
    }
  }

  private static Class<?> releaseClass(String name) {
    try {
      return Class.forName(
          ReleaseMapping.className(name), false, NativeWindowSmoke.class.getClassLoader());
    } catch (ClassNotFoundException failure) {
      throw new IllegalStateException("Cannot resolve optimized CBBG class " + name, failure);
    }
  }

  private static Field shownFrameField() {
    try {
      var field =
          releaseClass(CONTROLLER)
              .getDeclaredField(ReleaseMapping.memberName(CONTROLLER, "int shownFrame"));
      if (!field.trySetAccessible()) {
        throw new IllegalStateException("Cannot access the optimized CBBG noise frame");
      }
      return field;
    } catch (NoSuchFieldException failure) {
      throw new IllegalStateException("Cannot resolve the CBBG noise frame", failure);
    }
  }

  private int shownFrame() {
    try {
      return shownFrame.getInt(null);
    } catch (IllegalAccessException failure) {
      throw new IllegalStateException("Cannot read the CBBG noise frame", failure);
    }
  }
}
