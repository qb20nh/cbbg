package com.qb20nh.cbbg.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.qb20nh.cbbg.compat.AngelicaCompat;
import com.qb20nh.cbbg.render.ForgeDither;
import com.qb20nh.cbbg.render.ForgeFramebuffers;
import net.minecraft.client.Minecraft;
import net.minecraft.client.shader.Framebuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
  @WrapOperation(
      method = "startGame",
      at = @At(value = "NEW", target = "(IIZ)Lnet/minecraft/client/shader/Framebuffer;"))
  // skipcq: JAVA-W0324
  private Framebuffer cbbg$main(
      int width, int height, boolean depth, Operation<Framebuffer> original) {
    return ForgeFramebuffers.track(original.call(width, height, depth));
  }

  @Inject(method = "runGameLoop", at = @At("HEAD"))
  private void cbbg$prepareNoise(CallbackInfo ci) {
    ForgeDither.renderer().tick();
  }

  // Input ticks and render-start callbacks can toggle shaders during this frame.
  @Inject(
      method = "runGameLoop",
      at =
          @At(
              value = "INVOKE",
              target = "Lnet/minecraft/client/renderer/EntityRenderer;updateCameraAndRender(F)V"))
  private void cbbg$formats(CallbackInfo ci) {
    boolean shaders = AngelicaCompat.isShaderPackActive();
    ForgeFramebuffers.setSuppressed(shaders);
    ForgeDither.renderer().setSuppressed(shaders);
    ForgeFramebuffers.tick();
  }

  @WrapOperation(
      method = "runGameLoop",
      at =
          @At(
              value = "INVOKE",
              target = "Lnet/minecraft/client/shader/Framebuffer;framebufferRender(II)V"))
  // skipcq: JAVA-W0324
  private void cbbg$present(Framebuffer target, int width, int height, Operation<Void> original) {
    // A pipeline can also change during rendering. Never erase already-rendered storage here.
    ForgeDither.renderer().setSuppressed(AngelicaCompat.isShaderPackActive());
    ForgeDither.renderer().present(width, () -> original.call(target, width, height));
  }

  @Inject(method = "refreshResources", at = @At("RETURN"))
  private void cbbg$reload(CallbackInfo ci) {
    ForgeDither.renderer().resourcesReloaded();
  }

  @Inject(method = "shutdownMinecraftApplet", at = @At("HEAD"))
  private void cbbg$close(CallbackInfo ci) {
    ForgeDither.renderer().close();
  }
}
