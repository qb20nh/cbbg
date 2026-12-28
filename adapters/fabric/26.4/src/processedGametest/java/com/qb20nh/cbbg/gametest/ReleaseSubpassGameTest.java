package com.qb20nh.cbbg.gametest;

import com.google.gson.JsonParser;
import com.mojang.renderpearl.api.GpuFormat;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.NullMarked;

@NullMarked
public final class ReleaseSubpassGameTest implements FabricClientGameTest {
  private static final int TIMEOUT = 600;
  private final Field presentations = ReleaseClient.presentationCounter();

  @Override
  public void runTest(ClientGameTestContext context) {
    ReleaseClient.checkArtifactAndBackend(context);
    var evidence = Path.of(Objects.requireNonNull(System.getProperty("cbbg.test.evidence")));
    try (var world = context.worldBuilder().create()) {
      world.getConnection().waitForChunksRender();
      mode(context, "demo");
      awaitPresentation(context);
      context.takeScreenshot("cbbg-subpass-demo");
      resizeAndReload(context, 854, 480);
      resizeAndReload(context, 960, 540);
      for (int scale : new int[] {1, 2}) {
        var pixels =
            context.computeOnClient(
                client ->
                    PackagedReadback.capture(
                        GpuFormat.RGBA16_FLOAT,
                        scale,
                        evidence.resolve("rgba16f-" + scale + ".png")));
        context.waitFor(client -> pixels.isDone(), TIMEOUT);
        pixels.join();
      }
      var screen = context.computeOnClient(client -> ReleaseClient.settings(client.gui.screen()));
      context.runOnClient(client -> client.gui.setScreen(screen));
      context.waitFor(client -> Objects.equals(client.gui.screen(), screen), TIMEOUT);
      context.waitTicks(5);
      context.takeScreenshot("cbbg-subpass-settings");
      context.runOnClient(client -> client.gui.setScreen(null));
      mode(context, "disabled");
      context.waitFor(
          client -> {
            var color = client.gameRenderer.mainRenderTarget().getColorTexture();
            return color != null && color.getFormat() == GpuFormat.RGBA8_UNORM;
          },
          TIMEOUT);
      mode(context, "enabled");
      awaitPresentation(context);
    }
  }

  private static void mode(ClientGameTestContext context, String mode) {
    context.runOnClient(
        client ->
            Objects.requireNonNull(client.getConnection()).sendCommand("cbbg mode set " + mode));
    var config = FabricLoader.getInstance().getConfigDir().resolve("cbbg.json");
    try (var reader = Files.newBufferedReader(config)) {
      if (!mode.equalsIgnoreCase(
          JsonParser.parseReader(reader).getAsJsonObject().get("mode").getAsString())) {
        throw new AssertionError("CBBG did not enter " + mode);
      }
    } catch (IOException failure) {
      throw new AssertionError("Cannot read saved CBBG settings", failure);
    }
  }

  private void resizeAndReload(ClientGameTestContext context, int width, int height) {
    context.getInput().resizeWindow(width, height);
    context.waitFor(
        client -> {
          var target = client.gameRenderer.mainRenderTarget();
          return target.width == width && target.height == height;
        },
        TIMEOUT);
    var reload = context.computeOnClient(client -> client.reloadResourcePacks());
    context.waitFor(client -> reload.isDone(), TIMEOUT);
    reload.join();
    awaitPresentation(context);
    context.takeScreenshot("cbbg-subpass-reload-" + width);
  }

  private void awaitPresentation(ClientGameTestContext context) {
    long before = context.computeOnClient(client -> count());
    context.waitFor(
        client -> {
          var color = client.gameRenderer.mainRenderTarget().getColorTexture();
          return color != null && color.getFormat() == GpuFormat.RGBA16_FLOAT && count() > before;
        },
        TIMEOUT);
  }

  private long count() {
    try {
      return presentations.getLong(null);
    } catch (IllegalAccessException failure) {
      throw new AssertionError("Cannot read presentation counter", failure);
    }
  }
}
