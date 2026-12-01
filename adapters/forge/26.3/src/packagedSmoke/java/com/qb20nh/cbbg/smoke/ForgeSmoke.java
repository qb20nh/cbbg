package com.qb20nh.cbbg.smoke;

import com.google.gson.Gson;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.config.gui.CbbgConfigScreen;
import com.qb20nh.cbbg.render.DitherController;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@Mod("cbbg_smoke")
@NullMarked
public final class ForgeSmoke {
  private static @Nullable ForgeSmoke instance;
  private int frames;
  private int stage;
  private long presentationsBeforeDemo;

  public ForgeSmoke() {
    CbbgConfig.setMode(CbbgConfig.Mode.ENABLED);
    CbbgConfig.setPixelFormat(CbbgConfig.PixelFormat.RGBA16F);
    CbbgConfig.setStbnSize(16);
    CbbgConfig.setStbnDepth(8);
    CbbgConfig.setStbnSeed(0L);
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
    if (++frames > 1800) {
      throw new AssertionError("Timed out at Forge smoke stage " + stage);
    }
    if (DitherController.isDisabled()) {
      throw new AssertionError("CBBG renderer failed");
    }
    if (client.gui.overlay() != null || (stage != 1 && !DitherController.isReady())) {
      return;
    }
    String backend = RenderSystem.getDevice().getDeviceInfo().backendName();
    if (!backend.equalsIgnoreCase(System.getProperty("cbbg.test.backend", ""))) {
      throw new AssertionError("Unexpected Forge backend " + backend);
    }
    long presentations = DitherController.getPresentationCount();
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
        if (!(factory.apply(client, parent) instanceof CbbgConfigScreen)) {
          throw new AssertionError("Missing CBBG config screen in Forge's mod list");
        }
        CbbgConfig.setMode(CbbgConfig.Mode.DISABLED);
      }
      case 1 -> {
        checkFormat(client, GpuFormat.RGBA8_UNORM);
        if (DitherController.isReady()) {
          throw new AssertionError("Disabled renderer retained the active noise texture");
        }
        presentationsBeforeDemo = presentations;
        CbbgConfig.setMode(CbbgConfig.Mode.DEMO);
      }
      case 2 -> {
        checkFormat(client, GpuFormat.RGBA16_FLOAT);
        if (presentations <= presentationsBeforeDemo) {
          return;
        }
        writeReport(backend, presentations);
        instance = null;
        client.stop();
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

  private static void writeReport(String backend, long presentations) {
    Path report = Path.of(Objects.requireNonNull(System.getProperty("cbbg.test.report")));
    try {
      Files.writeString(
          report,
          new Gson()
              .toJson(Map.of("passed", true, "backend", backend, "presentations", presentations)));
    } catch (IOException error) {
      throw new IllegalStateException("Could not write the Forge smoke report", error);
    }
  }
}
