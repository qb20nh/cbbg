package com.qb20nh.cbbg.smoke.mixin;

import com.qb20nh.cbbg.smoke.ForgeSmoke;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.NullMarked;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
@NullMarked
public abstract class SmokeFrameMixin {
  @Inject(method = "renderFrame", at = @At("RETURN"))
  private void cbbgSmoke$afterFrame(boolean advanceGameTime, CallbackInfo ci) {
    ForgeSmoke.afterFrame();
  }
}
