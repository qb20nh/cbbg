package com.qb20nh.cbbg.gametest;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.renderer.RenderPipelines;
import org.jspecify.annotations.NullMarked;

/**
 * Checks float attachment rendering and vanilla screenshot entrypoints against the packaged mod.
 */
@NullMarked
public final class ReleaseReadbackGameTest implements FabricClientGameTest {
  @Override
  public void runTest(ClientGameTestContext context) {
    for (GpuFormat format : new GpuFormat[] {GpuFormat.RGBA16_FLOAT, GpuFormat.RGBA32_FLOAT}) {
      checkReadback(context, format, 1);
      checkReadback(context, format, 2);
    }
    checkShaderReload(context);
    checkReadback(context, GpuFormat.RGBA16_FLOAT, 1);
    checkReadback(context, GpuFormat.RGBA32_FLOAT, 1);
  }

  // Pipeline identity verifies cached reuse and replacement after shader reload.
  @SuppressWarnings("ReferenceEquality")
  private static void checkShaderReload(ClientGameTestContext context) {
    CompiledRenderPipeline variant =
        context.computeOnClient(
            client -> {
              TextureTarget target =
                  new TextureTarget("CBBG reload fixture", 2, 2, GpuFormat.RGBA16_FLOAT, null);
              try {
                var original = RenderSystem.getCompiledPipeline(RenderPipelines.TRACY_BLIT);
                try (RenderPass pass =
                    RenderSystem.getDevice()
                        .createCommandEncoder()
                        .createRenderPass(
                            () -> "CBBG float reload fixture",
                            Objects.requireNonNull(target.getColorTextureView()),
                            Optional.empty())) {
                  pass.setPipeline(original);
                  var first = ProcessedRenderObservations.selectedPipeline();
                  pass.setPipeline(original);
                  var second = ProcessedRenderObservations.selectedPipeline();
                  if (first == null || first == original || first != second || first.isClosed()) {
                    throw new AssertionError("Expected a live, cached float pipeline variant");
                  }
                  return first;
                }
              } finally {
                target.destroyBuffers();
              }
            });
    CompletableFuture<?> reload = context.computeOnClient(client -> client.reloadResourcePacks());
    context.waitFor(client -> reload.isDone(), 600);
    reload.join();
    context.runOnClient(
        client -> {
          if (!variant.isClosed()) {
            throw new AssertionError("Shader reload did not close the old float pipeline");
          }
        });
  }

  private static void checkReadback(
      ClientGameTestContext context, GpuFormat format, int downscaleFactor) {
    var evidence =
        Path.of(Objects.requireNonNull(System.getProperty("cbbg.test.evidence")))
            .resolve(
                "readback-"
                    + System.getProperty("cbbg.test.backend")
                    + "-"
                    + format
                    + "-"
                    + downscaleFactor
                    + ".png");
    var result =
        context.computeOnClient(
            client -> PackagedReadback.capture(format, downscaleFactor, evidence));
    context.waitFor(client -> result.isDone(), 200);
    result.join();
  }
}
