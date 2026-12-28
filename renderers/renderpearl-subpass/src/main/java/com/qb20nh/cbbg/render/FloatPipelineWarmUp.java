package com.qb20nh.cbbg.render;

import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout.Subpass;
import com.qb20nh.cbbg.Cbbg;
import com.qb20nh.cbbg.CbbgClient;
import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.mixin.PipelineCacheAccessor;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.RenderPassLayouts;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/** Optional render-thread work after required pipelines have passed validation. */
@NullMarked
public final class FloatPipelineWarmUp {
  private FloatPipelineWarmUp() {}

  public static void prepare(PipelineCache cache) {
    try {
      if (!CbbgConfig.get().preloadPipelines()
          || DitherController.isDisabled()
          || !CbbgClient.isEnabled()
          || FormatPolicy.requestedFormat(CbbgConfig.get().pixelFormat())
              != CbbgConfig.PixelFormat.RGBA16F) {
        return;
      }

      // Minecraft inserts successful lookups into this same map. Traverse a snapshot.
      var entries = ((PipelineCacheAccessor) (Object) cache).cbbg$entries();
      var keys = List.copyOf(entries.keySet());
      long start = System.nanoTime();
      int prepared = 0;
      int skipped = 0;
      for (var key : keys) {
        var candidate = floatKey(key);
        if (candidate == null || entries.containsKey(candidate)) continue;
        // A null result is not cached. First use can still retry the normal draw path.
        if (cache.get(candidate) == null) {
          skipped++;
        } else {
          prepared++;
        }
      }
      Cbbg.LOGGER.info(
          "Prepared {} float pipelines in {} ms ({} unavailable)",
          prepared,
          (System.nanoTime() - start) / 1_000_000L,
          skipped);
    } catch (RuntimeException | LinkageError failure) {
      // Only the optional pass stops. The cache and all successful entries belong to Minecraft.
      Cbbg.LOGGER.warn("Skipping remaining optional float pipelines for this reload", failure);
    }
  }

  private static PipelineCache.@Nullable Key floatKey(PipelineCache.Key key) {
    if (!"minecraft".equals(key.pipeline().getLocation().getNamespace())) return null;
    var pass = variant(key.subpass());
    return pass == null ? null : new PipelineCache.Key(key.pipeline(), pass);
  }

  @SuppressWarnings("ReferenceEquality") // Only Minecraft's two known layouts are eligible.
  static @Nullable Subpass variant(Subpass pass) {
    var layout = pass.renderPassLayout();
    if (layout != RenderPassLayouts.COLOR_ONLY && layout != RenderPassLayouts.COLOR_DEPTH) {
      return null;
    }
    int color = pass.colorAttachments().getByte(0);
    var formats = new ArrayList<>(layout.attachmentFormats());
    if (formats.get(color) != GpuFormat.RGBA8_UNORM) return null;
    formats.set(color, GpuFormat.RGBA16_FLOAT);
    return FloatRenderPasses.variant(layout, formats).subpass(pass.index());
  }
}
