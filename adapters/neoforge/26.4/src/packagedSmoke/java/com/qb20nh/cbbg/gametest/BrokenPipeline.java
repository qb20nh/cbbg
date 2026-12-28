package com.qb20nh.cbbg.gametest;

import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.blaze3d.pipeline.ShaderSource;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@NullMarked
final class BrokenPipeline {
  private BrokenPipeline() {}

  private static final Identifier DITHER_SHADER =
      Identifier.fromNamespaceAndPath("cbbg", "core/cbbg_dither");

  static PipelineCache create(Object source, AtomicInteger attempts) {
    return new PipelineCache(
        RenderSystem.getPipelineBuilder(), invalid((ShaderSource) source, attempts));
  }

  private static ShaderSource invalid(ShaderSource borrowed, AtomicInteger attempts) {
    return new ShaderSource() {
      @Override
      public @Nullable String getShader(Identifier id, ShaderType type) {
        String shader = borrowed.getShader(id, type);
        if (id.equals(DITHER_SHADER)) {
          attempts.incrementAndGet();
          return Objects.requireNonNull(shader)
              + "\n#error CBBG deliberate shader compilation failure\n";
        }
        return shader;
      }

      @Override
      public @Nullable CachedIncludeSource getInclude(Identifier id) {
        return borrowed.getInclude(id);
      }

      @Override
      public void close() {} // Minecraft's original cache owns the borrowed shader source.
    };
  }
}
