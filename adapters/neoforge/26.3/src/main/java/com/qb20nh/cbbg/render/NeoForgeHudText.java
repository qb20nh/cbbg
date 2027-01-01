package com.qb20nh.cbbg.render;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.NullMarked;

@NullMarked
public final class NeoForgeHudText {
  private NeoForgeHudText() {}

  public static void draw(GuiGraphicsExtractor graphics, Font font, Component text, int x) {
    graphics.text(font, text, x, GenerationNotifications.demoLabelY(), 0xFFFFFFFF, true);
  }
}
