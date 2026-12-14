package com.qb20nh.cbbg.render;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.components.toasts.ToastComponent;
import net.minecraft.network.chat.Component;

final class GenerationToast extends SystemToast {
  boolean hidden;

  GenerationToast(Component title, Component message) {
    super(SystemToastIds.PERIODIC_NOTIFICATION, title, message);
  }

  @Override
  public Visibility render(PoseStack graphics, ToastComponent component, long time) {
    return hidden ? Visibility.HIDE : super.render(graphics, component, time);
  }
}
