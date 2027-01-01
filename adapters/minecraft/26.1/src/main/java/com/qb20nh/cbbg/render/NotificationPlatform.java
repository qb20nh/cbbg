package com.qb20nh.cbbg.render;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@NullMarked
final class NotificationPlatform {
  private static SystemToast.SystemToastId toastId = new SystemToast.SystemToastId();

  private NotificationPlatform() {}

  static void chat(Component message) {
    Minecraft.getInstance().gui.getChat().addClientSystemMessage(message);
    Minecraft.getInstance().getNarrator().saySystemQueued(message);
  }

  static void toast(Component title, Component message) {
    SystemToast.addOrUpdate(Minecraft.getInstance().getToastManager(), toastId, title, message);
  }

  static @Nullable SystemToast currentToast() {
    return Minecraft.getInstance().getToastManager().getToast(SystemToast.class, toastId);
  }

  static void hideToast() {
    SystemToast.forceHide(Minecraft.getInstance().getToastManager(), toastId);
    toastId = new SystemToast.SystemToastId();
  }
}
