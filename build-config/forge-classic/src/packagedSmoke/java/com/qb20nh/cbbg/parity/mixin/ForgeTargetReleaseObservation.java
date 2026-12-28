package com.qb20nh.cbbg.parity.mixin;

import com.mojang.blaze3d.pipeline.MainTarget;
import com.mojang.blaze3d.pipeline.RenderTarget;
import org.jspecify.annotations.NullMarked;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@NullMarked
@Mixin(RenderTarget.class)
abstract class ForgeTargetReleaseObservation {
  @Unique
  private static final boolean cbbg$observeRelease =
      Boolean.getBoolean("cbbg.test.forge.resourceLifetime");

  @Unique private int cbbg$framebuffer;
  @Unique private int cbbg$color;
  @Unique private int cbbg$depth;

  @Inject(method = "destroyBuffers", at = @At("HEAD"))
  private void cbbg$captureLiveHandles(CallbackInfo ci) {
    if (!cbbg$observeRelease) return;
    var target = (RenderTarget) (Object) this;
    if (!(target instanceof MainTarget)
        || target.frameBufferId <= 0
        || !GL30.glIsFramebuffer(target.frameBufferId)) return;
    cbbg$framebuffer = target.frameBufferId;
    cbbg$color = target.getColorTextureId();
    cbbg$depth = target.getDepthTextureId();
    if (!GL11.glIsTexture(cbbg$color) || !GL11.glIsTexture(cbbg$depth)) {
      throw new AssertionError("Main framebuffer is missing live color or depth storage");
    }
  }

  @Inject(method = "destroyBuffers", at = @At("RETURN"))
  private void cbbg$confirmRelease(CallbackInfo ci) {
    if (cbbg$framebuffer == 0) return;
    if (GL30.glIsFramebuffer(cbbg$framebuffer)
        || GL11.glIsTexture(cbbg$color)
        || GL11.glIsTexture(cbbg$depth)) {
      throw new AssertionError("Main framebuffer or its attachments survived destruction");
    }
    System.out.println(
        "CBBG_FORGE_TARGET_RELEASE framebuffer="
            + cbbg$framebuffer
            + " color="
            + cbbg$color
            + " depth="
            + cbbg$depth);
    cbbg$framebuffer = 0;
  }
}
