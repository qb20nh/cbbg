package com.qb20nh.cbbg.smoke.mixin;

import com.qb20nh.cbbg.smoke.OptimizedLegacySmoke;
import java.io.IOException;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftClient.class)
public abstract class OptimizedClientMixin {
  @Inject(method = "runGameLoop", at = @At("RETURN"))
  private void cbbg$checkOptimizedPresentation(CallbackInfo ci) throws IOException {
    OptimizedLegacySmoke.tick();
  }
}
