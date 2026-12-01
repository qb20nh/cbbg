package com.qb20nh.cbbg.mixin;

import com.mojang.blaze3d.pipeline.MainTarget;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.qb20nh.cbbg.render.FloatAttachments;
import com.qb20nh.cbbg.render.MainTargets;
import java.util.function.Supplier;
import org.jspecify.annotations.NullMarked;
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
                  "Lcom/mojang/renderpearl/api/device/GpuDevice;createTexture(Ljava/util/function/Supplier;ILcom/mojang/renderpearl/api/GpuFormat;IIII)Lcom/mojang/renderpearl/api/textures/GpuTexture;"))
  private GpuTexture cbbg$allocateMain(
      GpuDevice device,
      Supplier<String> label,
      int usage,
      GpuFormat format,
      int width,
      int height,
      int layers,
      int mips) {
    GpuTexture texture =
        FloatAttachments.createMainOrOriginal(
            true, device, label, usage, format, width, height, layers, mips);
    // NeoForge can construct a main target through an overload of the vanilla constructor.
    MainTargets.track((MainTarget) (Object) this);
    return texture;
  }
}
