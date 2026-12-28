package com.qb20nh.cbbg.mixin;

import com.qb20nh.cbbg.render.ForgeFramebuffers;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.client.shader.ShaderGroup;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ShaderGroup.class)
abstract class ShaderGroupMixin {
  @Inject(method = "addTempTarget", at = @At("RETURN"))
  private void cbbg$track(String name, int width, int height, CallbackInfo ci) {
    Framebuffer target = ((ShaderGroup) (Object) this).getTempTarget(name);
    if (target != null) ForgeFramebuffers.track(target);
  }
}
