package com.qb20nh.cbbg.parity.mixin;

import com.qb20nh.cbbg.parity.ClassicOpenGlPixels;
import com.qb20nh.cbbg.parity.ForgeGameplayCapture;
import com.qb20nh.cbbg.parity.ForgePackagedSmoke;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.NullMarked;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@NullMarked
@Mixin(Minecraft.class)
abstract class ForgeOpenGlPresentation {
  @Inject(
      method = "runTick",
      at =
          @At(
              value = "INVOKE",
              target = "Lcom/mojang/blaze3d/pipeline/RenderTarget;blitToScreen(II)V"))
  private void cbbg$drawPixelFixture(boolean renderLevel, CallbackInfo ci) {
    ForgeGameplayCapture.beforeBlit();
    ClassicOpenGlPixels.beforeBlit((Minecraft) (Object) this, ForgePackagedSmoke::ditherDraws);
  }
}
