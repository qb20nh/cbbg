package com.qb20nh.cbbg.parity.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.qb20nh.cbbg.parity.ClassicPackagedSmoke;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(RenderTarget.class)
abstract class PresentationMixin {
  @Inject(method = "_blitToScreen", at = @At("RETURN"))
  private void cbbg$presented(CallbackInfo ci) {
    Minecraft client = Minecraft.getInstance();
    if ((Object) this == client.getMainRenderTarget()
        && client.level != null
        && client.screen == null) ClassicPackagedSmoke.presented();
  }
}
