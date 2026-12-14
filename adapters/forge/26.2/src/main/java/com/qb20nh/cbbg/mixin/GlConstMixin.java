package com.qb20nh.cbbg.mixin;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.opengl.GlConst;
import com.qb20nh.cbbg.render.GlFormatOverride;
import org.jspecify.annotations.NullMarked;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GlConst.class)
@NullMarked
public abstract class GlConstMixin {

  private GlConstMixin() {}

  @Inject(
      method = "toGlInternalId(Lcom/mojang/blaze3d/GpuFormat;Z)I",
      at = @At("HEAD"),
      cancellable = true)
  private static void cbbg$toGlInternalId(
      GpuFormat gpuFormat, boolean stencil, CallbackInfoReturnable<Integer> cir) {
    Integer override = GlFormatOverride.internalFormat(gpuFormat);
    if (override != null) cir.setReturnValue(override);
  }
}
