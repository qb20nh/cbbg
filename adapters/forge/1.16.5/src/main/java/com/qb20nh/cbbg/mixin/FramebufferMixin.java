package com.qb20nh.cbbg.mixin;

import com.qb20nh.cbbg.render.ForgeDither;
import com.qb20nh.cbbg.render.ForgeFramebuffers;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.shader.Framebuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Framebuffer.class)
abstract class FramebufferMixin {
  @Inject(
      method = "createBuffers",
      at =
          @At(value = "INVOKE", target = "Lnet/minecraft/client/shader/Framebuffer;checkStatus()V"))
  private void cbbg$refresh(int width, int height, boolean clearError, CallbackInfo ci) {
    Framebuffer target = (Framebuffer) (Object) this;
    if (ForgeFramebuffers.owns(target)) ForgeFramebuffers.refreshColor(target);
  }

  @Redirect(
      method = "_blitToScreen",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/Tessellator;end()V"))
  private void cbbg$present(Tessellator tessellator) {
    Framebuffer source = (Framebuffer) (Object) this;
    if (source == Minecraft.getInstance().getMainRenderTarget()) {
      ForgeDither.renderer().present(source.width, tessellator::end);
    } else {
      tessellator.end();
    }
  }
}
