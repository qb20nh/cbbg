package com.qb20nh.cbbg.mixin;

import com.qb20nh.cbbg.render.FabricDither;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LocalPlayer.class)
abstract class ClientCommandMixin {
  @Inject(method = "chat", at = @At("HEAD"), cancellable = true)
  private void cbbg$command(String input, CallbackInfo ci) {
    if (FabricDither.command(input)) ci.cancel();
  }
}
