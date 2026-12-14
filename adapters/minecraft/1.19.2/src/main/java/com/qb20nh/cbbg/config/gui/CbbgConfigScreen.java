package com.qb20nh.cbbg.config.gui;

import com.mojang.blaze3d.vertex.PoseStack;
import com.qb20nh.cbbg.platform.Text;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.screens.Screen;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@NullMarked
public final class CbbgConfigScreen extends ClassicConfigScreen {
  public CbbgConfigScreen(@Nullable Screen parent) {
    super(parent);
  }

  @Override
  public void render(PoseStack graphics, int mouseX, int mouseY, float partialTick) {
    renderBackground(graphics);
    int cx = width / 2;
    int cy = height / 2;
    int left = cx - CbbgConfigWidgets.CARD_WIDTH / 2;
    int top = cy - CbbgConfigWidgets.CARD_HEIGHT / 2;
    fill(
        graphics,
        left,
        top,
        left + CbbgConfigWidgets.CARD_WIDTH,
        top + CbbgConfigWidgets.CARD_HEIGHT,
        CbbgConfigWidgets.CARD_BG_COLOR);
    int right = left + CbbgConfigWidgets.CARD_WIDTH - 1;
    int bottom = top + CbbgConfigWidgets.CARD_HEIGHT - 1;
    int border = CbbgConfigWidgets.CARD_BORDER_COLOR;
    hLine(graphics, left, right, top, border);
    hLine(graphics, left, right, bottom, border);
    vLine(graphics, left, top, bottom, border);
    vLine(graphics, right, top, bottom, border);
    drawCenteredString(graphics, font, title, cx, top + 10, 0xFFFFFFFF);
    font.draw(
        graphics,
        Text.translatable("cbbg.config.seed.label").append(":"),
        cx - 100,
        top + 108,
        0xFFAAAAAA);
    Status status = status();
    if (status != null) {
      drawCenteredString(
          graphics,
          font,
          Text.translatable(status.key),
          cx,
          top + CbbgConfigWidgets.CARD_HEIGHT - 36,
          status.color);
    }
    super.render(graphics, mouseX, mouseY, partialTick);
    for (var child : children()) {
      if (child instanceof AbstractWidget widget && widget.isMouseOver(mouseX, mouseY)) {
        if (widget instanceof CycleButton<?> cycle) {
          renderTooltip(graphics, cycle.getTooltip(), mouseX, mouseY);
        }
        var tooltip = WidgetPlatform.tooltipFor(widget);
        if (tooltip != null) renderTooltip(graphics, tooltip, mouseX, mouseY);
      }
    }
  }
}
