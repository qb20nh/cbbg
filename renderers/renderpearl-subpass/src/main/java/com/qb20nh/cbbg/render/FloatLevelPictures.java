package com.qb20nh.cbbg.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.resource.RenderTargetDescriptor;
import com.mojang.blaze3d.resource.ResourceDescriptor;
import com.mojang.renderpearl.api.GpuFormat;
import com.qb20nh.cbbg.CbbgClient;
import org.jspecify.annotations.NullMarked;

/** Avoid quantizing sky and cloud gradients before the level is composited. */
@NullMarked
public final class FloatLevelPictures {
  private FloatLevelPictures() {}

  public static ResourceDescriptor<?> describe(
      String name, ResourceDescriptor<?> descriptor, RenderTarget main) {
    if (!isLevelColor(name) || !MainTargets.contains(main) || !CbbgClient.isEnabled()) {
      return descriptor;
    }
    var color = main.getColorTexture();
    if (color == null || color.isClosed()) return descriptor;
    return matchFormat(descriptor, color.getFormat());
  }

  static boolean isLevelColor(String name) {
    return "sky".equals(name) || "clouds".equals(name);
  }

  static ResourceDescriptor<?> matchFormat(ResourceDescriptor<?> descriptor, GpuFormat format) {
    if (format != GpuFormat.RGBA16_FLOAT
        || !(descriptor instanceof RenderTargetDescriptor target)) {
      return descriptor;
    }
    var color = target.color();
    if (color == null || color.format() != GpuFormat.RGBA8_UNORM) return descriptor;
    return new RenderTargetDescriptor(
        target.width(),
        target.height(),
        new RenderTargetDescriptor.TextureProperties(color.clearColor(), format),
        target.depth());
  }
}
