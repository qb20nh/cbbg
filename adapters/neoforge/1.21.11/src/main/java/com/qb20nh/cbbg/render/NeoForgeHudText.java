package com.qb20nh.cbbg.render;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.NullMarked;

@NullMarked
public final class NeoForgeHudText {
  private NeoForgeHudText() {}

  public static void draw(GuiGraphics graphics, Font font, Component text, int x) {
    graphics.drawString(font, text, x, GenerationNotifications.demoLabelY(), 0xFFFFFFFF, true);
  }
}
