package com.qb20nh.cbbg.gametest;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.FilterMode;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.RenderPipelines;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/** Exercises the float-texture pipeline and checks exact vanilla screenshot pixels. */
@NullMarked
public final class PackagedReadback {
  private PackagedReadback() {}

  public static CompletableFuture<@Nullable Void> capture(
      GpuFormat format, int downscaleFactor, Path evidence) {
    CompletableFuture<@Nullable Void> result = new CompletableFuture<>();
    TextureTarget source = new TextureTarget("CBBG float fixture", 2, 2, format, null);
    TextureTarget rendered = new TextureTarget("CBBG float pipeline", 2, 2, format, null);
    try {
      // Bottom row red/green, top row blue/white. Input alpha is zero;
      // vanilla screenshots intentionally produce opaque output.
      int[] components = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 1, 1, 1, 0};
      ByteBuffer pixels =
          ByteBuffer.allocateDirect(4 * format.blockSize()).order(ByteOrder.nativeOrder());
      for (int value : components) {
        if (format == GpuFormat.RGBA16_FLOAT) {
          pixels.putShort((short) (value == 0 ? 0 : 0x3c00));
        } else {
          pixels.putFloat(value);
        }
      }
      pixels.flip();
      RenderSystem.getDevice()
          .createCommandEncoder()
          .writeToTexture(
              Objects.requireNonNull(source.getColorTexture()), pixels, 0, 0, 0, 0, 2, 2);
      try (RenderPass pass =
          RenderSystem.getDevice()
              .createCommandEncoder()
              .createRenderPass(
                  () -> "CBBG float pipeline fixture",
                  Objects.requireNonNull(rendered.getColorTextureView()),
                  Optional.empty())) {
        pass.setPipeline(RenderSystem.getCompiledPipeline(RenderPipelines.TRACY_BLIT));
        RenderSystem.bindDefaultUniforms(pass);
        pass.setUniform(
            "InSampler",
            source.getColorTextureView(),
            RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
        pass.draw(3, 1, 0, 0);
      }
      Screenshot.takeScreenshot(
          rendered,
          downscaleFactor,
          image -> {
            try (image) {
              int size = 2 / downscaleFactor;
              if (image.getWidth() != size || image.getHeight() != size) {
                throw new AssertionError("Unexpected screenshot dimensions");
              }
              int[] expected =
                  downscaleFactor == 1
                      ? new int[] {0xff0000ff, 0xffffffff, 0xffff0000, 0xff00ff00}
                      : new int[] {0xff7f7f7f};
              for (int i = 0; i < expected.length; i++) {
                int actual = image.getPixel(i % size, i / size);
                if (actual != expected[i]) {
                  throw new AssertionError(
                      format
                          + " pixel "
                          + i
                          + ": expected "
                          + Integer.toHexString(expected[i])
                          + ", got "
                          + Integer.toHexString(actual));
                }
              }
              Files.createDirectories(Objects.requireNonNull(evidence.getParent()));
              image.writeToFile(evidence);
              result.complete(null);
            } catch (Throwable failure) {
              result.completeExceptionally(failure);
            } finally {
              rendered.destroyBuffers();
              source.destroyBuffers();
            }
          });
    } catch (Throwable failure) {
      rendered.destroyBuffers();
      source.destroyBuffers();
      result.completeExceptionally(failure);
    }
    return result;
  }
}
