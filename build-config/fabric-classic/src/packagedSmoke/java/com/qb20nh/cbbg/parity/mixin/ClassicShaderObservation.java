package com.qb20nh.cbbg.parity.mixin;

import com.qb20nh.cbbg.parity.ClassicPackagedSmoke;
import net.minecraft.client.renderer.ShaderInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ShaderInstance.class)
abstract class ClassicShaderObservation {
  @Inject(method = "apply", at = @At("RETURN"))
  private void cbbg$observeAppliedShader(CallbackInfo ci) {
    String name = ((ShaderInstance) (Object) this).getName();
    if (name.equals("cbbg:classic_dither") || name.equals("cbbg_classic_dither")) {
      ClassicPackagedSmoke.observePresentation();
    }
  }
}
