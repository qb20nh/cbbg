package com.qb20nh.cbbg.mixin;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.MainTarget;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.textures.GpuTexture;
import com.qb20nh.cbbg.CbbgClient;
import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.render.GlFormatOverride;
import com.qb20nh.cbbg.render.MainTargetFormatSupport;
import java.util.function.Supplier;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(MainTarget.class)
@NullMarked
public abstract class MainTargetMixin {

  @Redirect(
      method = "allocateColorAttachment",
      at =
          @At(
              value = "INVOKE",
              target =
                  "Lcom/mojang/blaze3d/systems/GpuDevice;createTexture(Ljava/util/function/Supplier;ILcom/mojang/blaze3d/GpuFormat;IIII)Lcom/mojang/blaze3d/textures/GpuTexture;"))
  private GpuTexture cbbg$allocateColorAttachment(
      GpuDevice device,
      @Nullable Supplier<String> label,
      @GpuTexture.Usage int usage,
      GpuFormat format,
      int width,
      int height,
      int depthOrLayers,
      int mipLevels) {
    if (!CbbgClient.isEnabled()) {
      return device.createTexture(label, usage, format, width, height, depthOrLayers, mipLevels);
    }

    CbbgConfig.PixelFormat requested = CbbgConfig.get().pixelFormat();
    CbbgConfig.PixelFormat effective = MainTargetFormatSupport.getEffective(requested);
    if (effective == CbbgConfig.PixelFormat.RGBA8) {
      return device.createTexture(label, usage, format, width, height, depthOrLayers, mipLevels);
    }

    GpuTexture texture;
    boolean isOpenGl = MainTargetFormatSupport.isOpenGl();

    if (isOpenGl) GlFormatOverride.pushMainTargetColor();
    try {
      texture =
          device.createTexture(
              label,
              usage,
              isOpenGl ? format : MainTargetFormatSupport.toGpuFormat(effective),
              width,
              height,
              depthOrLayers,
              mipLevels);
    } finally {
      if (isOpenGl) GlFormatOverride.popMainTargetColor();
    }

    return texture;
  }
}
