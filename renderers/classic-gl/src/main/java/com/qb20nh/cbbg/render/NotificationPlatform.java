package com.qb20nh.cbbg.render;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.components.toasts.ToastComponent;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

final class NotificationPlatform {
  private NotificationPlatform() {}

  static void chat(Component message) {
    Minecraft.getInstance().gui.getChat().addMessage(message);
  }

  static void toast(Component title, Component message) {
    var toasts = Minecraft.getInstance().getToasts();
    GenerationToast existing = current(toasts);
    if (existing == null || existing.hidden) {
      toasts.addToast(new GenerationToast(title, message));
    } else {
      existing.reset(title, message);
    }
  }

  static @Nullable GenerationToast currentToast() {
    return current(Minecraft.getInstance().getToasts());
  }

  static void hideToast() {
    GenerationToast existing = currentToast();
    if (existing != null) existing.hidden = true;
  }

  private static @Nullable GenerationToast current(ToastComponent toasts) {
    return toasts.getToast(GenerationToast.class, SystemToast.SystemToastIds.PERIODIC_NOTIFICATION);
  }
}
