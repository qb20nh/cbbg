package com.qb20nh.cbbg.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.qb20nh.cbbg.render.FabricFramebuffers;
import net.minecraft.client.renderer.PostChain;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PostChain.class)
abstract class ShaderGroupMixin {
  @Inject(method = "addTempTarget", at = @At("RETURN"))
  private void cbbg$track(String name, int width, int height, CallbackInfo ci) {
    RenderTarget target = ((PostChain) (Object) this).getTempTarget(name);
    if (target != null) FabricFramebuffers.track(target);
  }
}
