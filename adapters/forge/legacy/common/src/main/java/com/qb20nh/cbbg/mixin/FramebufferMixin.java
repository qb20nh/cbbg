package com.qb20nh.cbbg.mixin;

import com.qb20nh.cbbg.render.ForgeFramebuffers;
import net.minecraft.client.shader.Framebuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Framebuffer.class)
public abstract class FramebufferMixin {
  @Inject(
      method = "createFramebuffer",
      at =
          @At(
              value = "INVOKE",
              target = "Lnet/minecraft/client/shader/Framebuffer;framebufferClear()V"))
  private void cbbgRefreshColor(int width, int height, CallbackInfo ci) {
    Framebuffer target = (Framebuffer) (Object) this;
    if (ForgeFramebuffers.owns(target)) ForgeFramebuffers.refreshColor(target);
  }
}
