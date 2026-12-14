package com.qb20nh.cbbg.parity.mixin;

import com.qb20nh.cbbg.parity.ClassicPackagedSmoke;
import net.minecraft.client.gui.Gui;
import org.jspecify.annotations.NullMarked;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@NullMarked
@Mixin(Gui.class)
public abstract class ClassicHudBatchingMixin {
  @Inject(method = "renderHotbar", at = @At("HEAD"))
  private void cbbg$observeHudBatching(CallbackInfo info) {
    if (!Boolean.getBoolean("cbbg.test.stack")) return;
    try {
      if (Boolean.TRUE.equals(
          Class.forName("net.raphimc.immediatelyfast.feature.batching.BatchingBuffers")
              .getMethod("isHudBatching")
              .invoke(null))) {
        ClassicPackagedSmoke.observeHudBatching();
      }
    } catch (ReflectiveOperationException failure) {
      throw new LinkageError("Cannot observe ImmediatelyFast HUD batching", failure);
    }
  }
}
