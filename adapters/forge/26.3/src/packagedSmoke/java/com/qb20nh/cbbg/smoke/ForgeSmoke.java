package com.qb20nh.cbbg.smoke;

import com.google.gson.Gson;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.qb20nh.cbbg.gametest.PackagedReadback;
import com.qb20nh.cbbg.gametest.ReleaseMapping;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@Mod("cbbg_smoke")
@NullMarked
public final class ForgeSmoke {
  private static final String CONTROLLER = "com.qb20nh.cbbg.render.DitherController";
  private static final String CONFIG = "com.qb20nh.cbbg.config.CbbgConfig";
  private static final boolean OPTIMIZED = ForgeSmoke.class.getResource("/cbbg-test.map") != null;
  private static @Nullable ForgeSmoke instance;

  private final Class<?> settingsScreen =
      packagedClass("com.qb20nh.cbbg.config.gui.CbbgConfigScreen");
  private final Field presentationCounter =
      field(CONTROLLER, "presentations", "long presentations");
  private final Field noiseFrames =
      field(CONTROLLER, "frames", "com.mojang.blaze3d.platform.NativeImage[] frames");
  private final Field rendererFailed = field(CONTROLLER, "failed", "boolean failed");
  private final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
  private final @Nullable String world = System.getProperty("cbbg.test.world");
  private int stage;
  private long presentationsBeforeDemo;
  private long presentationsBeforeWorld;
  private @Nullable CompletableFuture<@Nullable Void> readback;

  public ForgeSmoke() {
    setMode("ENABLED");
    setEnum("setPixelFormat", CONFIG + "$PixelFormat", "RGBA16F");
    setConfig("setStbnSize", "int", int.class, 16);
    setConfig("setStbnDepth", "int", int.class, 8);
    setConfig("setStbnSeed", "long", long.class, 0L);
    instance = this;
  }

  public static void afterFrame() {
    ForgeSmoke smoke = instance;
    if (smoke != null) {
      smoke.checkFrame();
    }
  }

  private void checkFrame() {
    Minecraft client = Minecraft.getInstance();
    if (System.nanoTime() - deadline > 0) {
      throw new AssertionError("Timed out at Forge smoke stage " + stage);
    }
    if (Boolean.TRUE.equals(read(rendererFailed))) {
      throw new AssertionError("CBBG renderer failed");
    }
    boolean hasNoise = read(noiseFrames) != null;
    if (client.gui.overlay() != null || (stage != 1 && !hasNoise)) {
      return;
    }
    String backend = RenderSystem.getDevice().getDeviceInfo().backendName();
    if (!backend.equalsIgnoreCase(System.getProperty("cbbg.test.backend", ""))) {
      throw new AssertionError("Unexpected Forge backend " + backend);
    }
    long presentations = (Long) Objects.requireNonNull(read(presentationCounter));
    if (stage <= 2) {
      checkMenuPresentation(client, backend, presentations, hasNoise);
    } else {
      checkWorldPresentation(client, backend, presentations);
    }
  }

  private void checkMenuPresentation(
      Minecraft client, String backend, long presentations, boolean hasNoise) {
    switch (stage) {
      case 0 -> {
        checkFormat(client, GpuFormat.RGBA16_FLOAT);
        if (presentations == 0) {
          return;
        }
        var parent = client.gui.screen();
        if (parent == null) {
          return;
        }
        var container = ModList.getModContainerById("cbbg").orElseThrow();
        var factory = ConfigScreenHandler.getScreenFactoryFor(container.getModInfo()).orElseThrow();
        if (!settingsScreen.isInstance(factory.apply(client, parent))) {
          throw new AssertionError("Missing CBBG config screen in Forge's mod list");
        }
        setMode("DISABLED");
      }
      case 1 -> {
        checkFormat(client, GpuFormat.RGBA8_UNORM);
        if (hasNoise) {
          throw new AssertionError("Disabled renderer retained the active noise texture");
        }
        presentationsBeforeDemo = presentations;
        setMode("DEMO");
      }
      case 2 -> {
        checkFormat(client, GpuFormat.RGBA16_FLOAT);
        if (presentations <= presentationsBeforeDemo) {
          return;
        }
        if (world == null) {
          finish(client, backend, presentations);
        } else {
          presentationsBeforeWorld = presentations;
          setMode("ENABLED");
          // World loading draws its progress screen before openWorld returns.
          stage = 3;
          client.createWorldOpenFlows().openWorld(world, () -> {});
          return;
        }
      }
      default -> throw new AssertionError("Unexpected Forge smoke stage " + stage);
    }
    stage++;
  }

  private void checkWorldPresentation(Minecraft client, String backend, long presentations) {
    switch (stage) {
      case 3 -> {
        if (client.level == null
            || client.player == null
            || presentations <= presentationsBeforeWorld) {
          return;
        }
        checkFormat(client, GpuFormat.RGBA16_FLOAT);
        startReadback(1);
      }
      case 4, 5 -> {
        var pending = Objects.requireNonNull(readback);
        if (!pending.isDone()) {
          return;
        }
        pending.join();
        if (stage == 4) {
          startReadback(2);
        } else {
          finish(client, backend, presentations);
        }
      }
      default -> throw new AssertionError("Unexpected Forge smoke stage " + stage);
    }
    stage++;
  }

  private static void checkFormat(Minecraft client, GpuFormat expected) {
    var target = client.gameRenderer.mainRenderTarget();
    var color = target.getColorTexture();
    if (color == null || color.getFormat() != expected || target.getDepthTexture() == null) {
      throw new AssertionError("Expected main color attachment " + expected + " with depth");
    }
  }

  private void startReadback(int factor) {
    Path image = reportPath().toAbsolutePath().resolveSibling("readback-" + factor + ".png");
    readback = PackagedReadback.capture(GpuFormat.RGBA16_FLOAT, factor, image);
  }

  private void finish(Minecraft client, String backend, long presentations) {
    try {
      Files.writeString(
          reportPath(),
          new Gson()
              .toJson(
                  Map.of(
                      "passed",
                      true,
                      "backend",
                      backend,
                      "presentations",
                      presentations,
                      "worldReadback",
                      world != null)));
    } catch (IOException error) {
      throw new IllegalStateException("Could not write the Forge smoke report", error);
    }
    instance = null;
    client.stop();
  }

  private static Path reportPath() {
    return Path.of(Objects.requireNonNull(System.getProperty("cbbg.test.report")));
  }

  private static void setMode(String value) {
    setEnum("setMode", CONFIG + "$Mode", value);
  }

  private static void setEnum(String setter, String type, String value) {
    Object constant = Objects.requireNonNull(read(field(type, value, type + " " + value)));
    setConfig(setter, type, packagedClass(type), constant);
  }

  private static void setConfig(String setter, String parameter, Class<?> type, Object value) {
    try {
      String name = member(CONFIG, setter, "void " + setter + "(" + parameter + ")");
      var method = packagedClass(CONFIG).getDeclaredMethod(name, type);
      if (!method.trySetAccessible()) {
        throw new IllegalStateException("Cannot access CBBG setting " + setter);
      }
      method.invoke(null, value);
    } catch (ReflectiveOperationException failure) {
      throw new IllegalStateException("Cannot set CBBG setting " + setter, failure);
    }
  }

  private static @Nullable Object read(Field field) {
    try {
      return field.get(null);
    } catch (IllegalAccessException failure) {
      throw new IllegalStateException("Cannot read CBBG field " + field.getName(), failure);
    }
  }

  private static Field field(String owner, String name, String declaration) {
    try {
      var field = packagedClass(owner).getDeclaredField(member(owner, name, declaration));
      if (!field.trySetAccessible()) {
        throw new IllegalStateException("Cannot access CBBG field " + declaration);
      }
      return field;
    } catch (ReflectiveOperationException failure) {
      throw new IllegalStateException("Cannot resolve CBBG field " + declaration, failure);
    }
  }

  private static String member(String owner, String name, String declaration) {
    return OPTIMIZED ? ReleaseMapping.memberName(owner, declaration) : name;
  }

  private static Class<?> packagedClass(String name) {
    try {
      return Class.forName(OPTIMIZED ? ReleaseMapping.className(name) : name);
    } catch (ClassNotFoundException failure) {
      throw new IllegalStateException("Cannot resolve CBBG class " + name, failure);
    }
  }
}
