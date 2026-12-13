package com.qb20nh.cbbg.parity.mixin;

import com.qb20nh.cbbg.parity.ForgeNoiseLifetime;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.NullMarked;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@NullMarked
@Mixin(Minecraft.class)
abstract class ForgeShutdownObservation {
  // Observe after the mod's HEAD callback, while the window still owns its context.
  @Inject(
      method = "close",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;close()V"))
  private void cbbg$observeClose(CallbackInfo ci) {
    if (ForgeNoiseLifetime.ACTIVE) ForgeNoiseLifetime.afterShutdown();
  }
}
