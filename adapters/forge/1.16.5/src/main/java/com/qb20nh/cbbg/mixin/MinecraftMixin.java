package com.qb20nh.cbbg.mixin;

import com.qb20nh.cbbg.render.ForgeDither;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class MinecraftMixin {
  @Inject(method = "close", at = @At("HEAD"))
  private void cbbg$close(CallbackInfo ci) {
    ForgeDither.renderer().close();
  }
}
