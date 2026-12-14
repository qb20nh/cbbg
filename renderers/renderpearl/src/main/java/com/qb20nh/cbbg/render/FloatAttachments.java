package com.qb20nh.cbbg.render;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.qb20nh.cbbg.CbbgClient;
import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.config.CbbgConfig.PixelFormat;
import java.util.function.Supplier;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/** Allocates a color attachment using the shared precision policy. */
@NullMarked
public final class FloatAttachments {
  private FloatAttachments() {}

  public static GpuTexture createMainOrOriginal(
      boolean mainTarget,
      GpuDevice device,
      @Nullable Supplier<String> label,
      int usage,
      GpuFormat original,
      int width,
      int height,
      int depthOrLayers,
      int mipLevels) {
    if (mainTarget && original == GpuFormat.RGBA8_UNORM) {
      CbbgConfig config = CbbgConfig.get();
      if (CbbgClient.isEnabled()) {
        return create(
            device, label, usage, config.pixelFormat(), width, height, depthOrLayers, mipLevels);
      }
    }
    if (!mainTarget && MenuBlurScope.format() != null && original == MenuBlurScope.format()) {
      String name = label == null ? null : label.get();
      if (name != null && name.startsWith("FBO ")) {
        return create(
            device,
            label,
            usage,
            original == GpuFormat.RGBA32_FLOAT ? PixelFormat.RGBA32F : PixelFormat.RGBA16F,
            width,
            height,
            depthOrLayers,
            mipLevels);
      }
    }
    return device.createTexture(label, usage, original, width, height, depthOrLayers, mipLevels);
  }

  public static GpuTexture create(
      GpuDevice device,
      @Nullable Supplier<String> label,
      int usage,
      PixelFormat requested,
      int width,
      int height,
      int depthOrLayers,
      int mipLevels) {
    GpuFormat format =
        FormatPolicy.requestedFormat(requested) == PixelFormat.RGBA16F
            ? GpuFormat.RGBA16_FLOAT
            : GpuFormat.RGBA8_UNORM;
    return device.createTexture(label, usage, format, width, height, depthOrLayers, mipLevels);
  }
}
