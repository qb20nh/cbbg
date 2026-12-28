package com.qb20nh.cbbg.parity.mixin;

import com.qb20nh.cbbg.parity.ClassicNotificationObservation;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.components.toasts.Toast;
import net.minecraft.client.gui.components.toasts.ToastComponent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SystemToast.class)
@NullMarked
abstract class ClassicToastObservation {
  @Shadow private @Nullable Component title;
  @Shadow private @Nullable List<FormattedCharSequence> messageLines;

  @Inject(method = "render", at = @At("RETURN"))
  private void cbbg$observeRenderedToast(
      GuiGraphics graphics,
      ToastComponent toasts,
      long time,
      CallbackInfoReturnable<Toast.Visibility> result) {
    if (result.getReturnValue() == Toast.Visibility.SHOW && title != null && messageLines != null) {
      ClassicNotificationObservation.observeToast(title, messageLines, time);
    }
  }
}
