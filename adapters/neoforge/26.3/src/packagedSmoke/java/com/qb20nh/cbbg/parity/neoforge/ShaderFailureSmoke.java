package com.qb20nh.cbbg.parity.neoforge;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.qb20nh.cbbg.gametest.PackagedShaderFailure;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import org.joml.Vector4f;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/** Exercises failure, fallback, and recovery with the installed renderer and screenshot path. */
@NullMarked
final class ShaderFailureSmoke {
  private static final Logger LOGGER = LogUtils.getLogger();
  private static final String PRESENTATION = "com.qb20nh.cbbg.render.DitherPresentation";
  private static final String PASS = "com.qb20nh.cbbg.render.DitherPass";
  private static final String CONTROLLER = "com.qb20nh.cbbg.render.DitherController";
  private static final int RED = 0xffff0000;
  private static final Path CONFIG = Path.of("config", "cbbg.json");

  private final CompletableFuture<@Nullable Void> capture = new CompletableFuture<>();
  private final long beforeFailure;
  private final int attempts;
  private int ticks;
  private Phase phase = Phase.FAILED;

  @SuppressWarnings("ReferenceEquality") // The fallback must retain this exact main-target texture.
  ShaderFailureSmoke(Minecraft client, long presentations) throws IOException {
    var main = client.gameRenderer.mainRenderTarget();
    var input = Objects.requireNonNull(main.getColorTexture());
    var pass = read(PRESENTATION, PASS + " PASS", null);
    var output = libraryOutput(pass);
    var previousOutput = Objects.requireNonNull(output.getColorTexture());
    var noise =
        (GpuTextureView)
            read(
                PRESENTATION, "com.mojang.renderpearl.api.textures.GpuTextureView noiseView", null);
    var previousNoise = noise.texture();
    if (previousOutput.isClosed() || previousNoise.isClosed()) {
      throw new AssertionError("The healthy screenshot did not allocate live dither textures");
    }
    beforeFailure = presentations;
    String settings = Files.readString(CONFIG);
    attempts =
        PackagedShaderFailure.run(
            () -> {
              RenderSystem.getDevice()
                  .createCommandEncoder()
                  .clearColorTexture(input, new Vector4f(1, 0, 0, 1));
              Screenshot.takeScreenshot(
                  main,
                  image -> {
                    try (image) {
                      for (int pixel : image.getPixels()) {
                        if (pixel != RED) {
                          throw new AssertionError("Shader fallback changed the input color");
                        }
                      }
                      image.writeToFile(Path.of("cbbg-shader-fallback.png"));
                      capture.complete(null);
                    } catch (IOException | RuntimeException | AssertionError failure) {
                      capture.completeExceptionally(failure);
                    }
                  });
            });
    if (attempts <= 0
        || !failed()
        || !previousOutput.isClosed()
        || !previousNoise.isClosed()
        || input.isClosed()
        || main.getColorTexture() != input
        || !Files.readString(CONFIG).equals(settings)) {
      throw new AssertionError(
          "Shader failure did not preserve input and settings or release dither textures");
    }
    DebugSmoke.check(client, "ENABLED", true);
  }

  boolean advance(Minecraft client, long presentations) {
    return switch (phase) {
      case FAILED -> checkFallback(client, presentations);
      case DISABLED -> enableAgain(client, presentations);
      case RECOVERING -> checkRecovery(client, presentations);
    };
  }

  private boolean checkFallback(Minecraft client, long presentations) {
    if (!failed() || presentations != beforeFailure) {
      throw new AssertionError("Dithering continued after the shader failure");
    }
    if (!capture.isDone() || ++ticks < 12) {
      return false;
    }
    capture.join();
    LOGGER.info("CBBG_SMOKE_SHADER_FALLBACK_OK attempts={} presentations=0 closed=true", attempts);
    Objects.requireNonNull(client.getConnection()).sendCommand("cbbg mode set disabled");
    phase = Phase.DISABLED;
    return false;
  }

  private boolean enableAgain(Minecraft client, long presentations) {
    if (PackagedSmoke.format(client) != GpuFormat.RGBA8_UNORM) {
      return false;
    }
    if (presentations != beforeFailure) {
      throw new AssertionError("Dithering ran before the recovery toggle");
    }
    Objects.requireNonNull(client.getConnection()).sendCommand("cbbg mode set enabled");
    phase = Phase.RECOVERING;
    return false;
  }

  private boolean checkRecovery(Minecraft client, long presentations) {
    long draws = presentations - beforeFailure;
    if (draws < 24) {
      return false;
    }
    if (failed() || PackagedSmoke.format(client) != GpuFormat.RGBA16_FLOAT) {
      throw new AssertionError("Dithering did not recover after the shader failure");
    }
    LOGGER.info("CBBG_SMOKE_SHADER_RECOVERY_OK format=RGBA16_FLOAT presentations={}", draws);
    return true;
  }

  // NeoForge packages the pass in the standalone library, outside the mod's ProGuard mapping.
  private static TextureTarget libraryOutput(Object pass) {
    try {
      var field = pass.getClass().getDeclaredField("output");
      field.setAccessible(true);
      return (TextureTarget) Objects.requireNonNull(field.get(pass));
    } catch (ReflectiveOperationException failure) {
      throw new LinkageError("Cannot inspect the installed library output", failure);
    }
  }

  private static boolean failed() {
    return (Boolean) read(CONTROLLER, "boolean failed", null);
  }

  private static Object read(String owner, String declaration, @Nullable Object instance) {
    try {
      return Objects.requireNonNull(PackagedSmoke.releaseField(owner, declaration).get(instance));
    } catch (IllegalAccessException failure) {
      throw new LinkageError("Cannot inspect the installed shader failure state", failure);
    }
  }

  private enum Phase {
    FAILED,
    DISABLED,
    RECOVERING
  }
}
