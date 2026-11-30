package com.qb20nh.cbbg.smoke.mixin;

import com.qb20nh.cbbg.smoke.OptimizedLegacySmoke;
import net.minecraft.client.gl.Framebuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Framebuffer.class)
public abstract class OptimizedFramebufferMixin {
  @Inject(method = "draw(II)V", at = @At("HEAD"))
  private void cbbg$paintSwatch(int width, int height, CallbackInfo ci) {
    Framebuffer target = (Framebuffer) (Object) this;
    if (OptimizedLegacySmoke.observes(target)) OptimizedLegacySmoke.paint(target);
  }

  @Inject(method = "draw(II)V", at = @At("RETURN"))
  private void cbbg$captureSwatch(int width, int height, CallbackInfo ci) {
    Framebuffer target = (Framebuffer) (Object) this;
    if (OptimizedLegacySmoke.observes(target)) OptimizedLegacySmoke.sample(target, width, height);
  }
}
