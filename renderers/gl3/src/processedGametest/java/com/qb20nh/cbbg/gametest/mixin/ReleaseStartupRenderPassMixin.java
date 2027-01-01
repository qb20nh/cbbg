package com.qb20nh.cbbg.gametest.mixin;

import com.qb20nh.cbbg.gametest.ReleaseObservations;
import com.qb20nh.cbbg.gametest.ReleaseStartupObservations;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.NullMarked;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
@NullMarked
public abstract class ReleaseStartupRenderPassMixin {
  @Unique private long cbbgTestPresentations;

  // Direct screen draws skip DitherPass.render. Both paths count successful presentations.
  @Inject(method = "runTick(Z)V", at = @At("RETURN"))
  private void cbbgTestDraw(CallbackInfo ci) {
    long count = ReleaseObservations.presentations();
    if (count > cbbgTestPresentations) ReleaseStartupObservations.draw();
    cbbgTestPresentations = count;
  }
}
