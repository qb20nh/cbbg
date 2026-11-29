package com.qb20nh.cbbg.gametest;

import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.ShaderSource;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import java.lang.reflect.Field;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/** Installs an invalid dither shader for one synchronous draw, restoring Minecraft's caches. */
@NullMarked
public final class PackagedShaderFailure {
  private static final Identifier DITHER_SHADER =
      Identifier.fromNamespaceAndPath("cbbg", "core/cbbg_dither");

  private PackagedShaderFailure() {}

  public static int run(Runnable draw) {
    Field fallbackField = field(RenderSystem.class, "fallbackPipelineCache");
    var fallback = (PipelineCache) Objects.requireNonNull(read(fallbackField, null));
    var current = (PipelineCache) read(field(RenderSystem.class, "currentPipelineCache"), null);
    var borrowed =
        (ShaderSource)
            Objects.requireNonNull(
                read(
                    field(PipelineCache.class, "shaderSource"),
                    current == null ? fallback : current));
    AtomicInteger attempts = new AtomicInteger();
    try (var broken = new PipelineCache(RenderSystem.getDevice(), invalid(borrowed, attempts))) {
      var previous = RenderSystem.setCurrentPipelineCache(broken);
      try {
        replaceFallback(fallbackField, broken);
        draw.run();
      } finally {
        try {
          RenderSystem.setCurrentPipelineCache(previous);
        } finally {
          replaceFallback(fallbackField, fallback);
        }
      }
    }
    return attempts.get();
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

  private static Field field(Class<?> owner, String name) {
    try {
      Field field = owner.getDeclaredField(name);
      field.setAccessible(true);
      return field;
    } catch (NoSuchFieldException failure) {
      throw new LinkageError("Cannot inspect " + name, failure);
    }
  }

  private static @Nullable Object read(Field field, @Nullable Object instance) {
    try {
      return field.get(instance);
    } catch (IllegalAccessException failure) {
      throw new LinkageError("Cannot read " + field.getName(), failure);
    }
  }

  private static void replaceFallback(Field field, PipelineCache cache) {
    try {
      field.set(null, cache);
    } catch (IllegalAccessException failure) {
      throw new LinkageError("Cannot replace the test fallback cache", failure);
    }
  }
}
