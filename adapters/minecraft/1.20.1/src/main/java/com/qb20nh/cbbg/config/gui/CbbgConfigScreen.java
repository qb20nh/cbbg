package com.qb20nh.cbbg.config.gui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@NullMarked
public final class CbbgConfigScreen extends ClassicConfigScreen {
  public CbbgConfigScreen(@Nullable Screen parent) {
    super(parent);
  }

  @Override
  public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
    renderBackground(graphics);
    int cx = width / 2;
    int cy = height / 2;
    int left = cx - CbbgConfigWidgets.CARD_WIDTH / 2;
    int top = cy - CbbgConfigWidgets.CARD_HEIGHT / 2;
    graphics.fill(
        left,
        top,
        left + CbbgConfigWidgets.CARD_WIDTH,
        top + CbbgConfigWidgets.CARD_HEIGHT,
        CbbgConfigWidgets.CARD_BG_COLOR);
    graphics.renderOutline(
        left,
        top,
        CbbgConfigWidgets.CARD_WIDTH,
        CbbgConfigWidgets.CARD_HEIGHT,
        CbbgConfigWidgets.CARD_BORDER_COLOR);
    graphics.drawCenteredString(font, title, cx, top + 10, 0xFFFFFFFF);
    graphics.drawString(
        font,
        Component.translatable("cbbg.config.seed.label").append(":"),
        cx - 100,
        top + 108,
        0xFFAAAAAA,
        false);
    Status status = status();
    if (status != null) {
      graphics.drawCenteredString(
          font,
          Component.translatable(status.key),
          cx,
          top + CbbgConfigWidgets.CARD_HEIGHT - 36,
          status.color);
    }
    super.render(graphics, mouseX, mouseY, partialTick);
  }
}
