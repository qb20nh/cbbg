package com.qb20nh.cbbg.parity.mixin;

import com.qb20nh.cbbg.parity.ForgePackagedSmoke;
import net.minecraft.client.gui.Gui;
import org.jspecify.annotations.NullMarked;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@NullMarked
@Mixin(Gui.class)
public abstract class ForgeHudBatchingMixin {
  @Inject(
      method = "renderHotbar",
      at =
          @At(
              value = "INVOKE",
              ordinal = 0,
              target =
                  "Lnet/minecraft/client/gui/GuiGraphics;pose()Lcom/mojang/blaze3d/vertex/PoseStack;"))
  private void cbbg$observeHudBatching(CallbackInfo info) {
    ForgePackagedSmoke.observeHudBatching();
  }
}
