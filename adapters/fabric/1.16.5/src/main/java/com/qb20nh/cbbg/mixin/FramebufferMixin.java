package com.qb20nh.cbbg.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.vertex.Tesselator;
import com.qb20nh.cbbg.render.FabricDither;
import com.qb20nh.cbbg.render.FabricFramebuffers;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(RenderTarget.class)
abstract class FramebufferMixin {
  @Inject(method = "createBuffers", at = @At("RETURN"))
  private void cbbg$refresh(int width, int height, boolean clearError, CallbackInfo ci) {
    RenderTarget target = (RenderTarget) (Object) this;
    if (FabricFramebuffers.owns(target)) FabricFramebuffers.refreshColor(target);
  }

  @Redirect(
      method = "_blitToScreen",
      at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/Tesselator;end()V"))
  private void cbbg$present(Tesselator tessellator) {
    RenderTarget source = (RenderTarget) (Object) this;
    if (source == Minecraft.getInstance().getMainRenderTarget()) {
      FabricDither.renderer().present(source.width, tessellator::end);
    } else {
      tessellator.end();
    }
  }
}
