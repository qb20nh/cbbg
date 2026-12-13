package com.qb20nh.cbbg.config.gui;

import com.mojang.blaze3d.vertex.PoseStack;
import com.qb20nh.cbbg.compat.iris.IrisCompat;
import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.render.ClassicDither;
import com.qb20nh.cbbg.render.ClassicFramebuffers;
import com.qb20nh.cbbg.render.ClassicNoise;
import java.util.Objects;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@NullMarked
public final class CbbgConfigScreen extends Screen {
  private final @Nullable Screen parent;

  public CbbgConfigScreen(@Nullable Screen parent) {
    super(Component.translatable("cbbg.config.title"));
    this.parent = parent;
  }

  @Override
  protected void init() {
    new CbbgConfigWidgets(
            this::addRenderableWidget,
            font,
            width,
            height,
            ClassicDither.hasFailed(),
            this::confirmGeneration,
            this::onClose)
        .init();
  }

  private void confirmGeneration() {
    CbbgConfig config = CbbgConfig.get();
    var client = Objects.requireNonNull(minecraft);
    client.setScreen(
        new ConfirmScreen(
            confirmed -> {
              if (confirmed) ClassicNoise.reload(true);
              client.setScreen(this);
            },
            Component.translatable("cbbg.config.confirm.regenerate_stbn.title"),
            Component.translatable(
                "cbbg.config.confirm.regenerate_stbn.message",
                config.stbnSize(),
                config.stbnDepth(),
                config.stbnSeed())));
  }

  @Override
  public void onClose() {
    Objects.requireNonNull(minecraft).setScreen(parent);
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
        Component.translatable("cbbg.config.seed.label").append(":"),
        cx - 100,
        top + 132,
        0xFFAAAAAA);
    if (IrisCompat.isShaderPackActive()) {
      drawCenteredString(
          graphics,
          font,
          Component.translatable("cbbg.config.status.iris_active"),
          cx,
          top + CbbgConfigWidgets.CARD_HEIGHT - 36,
          0xFFFFAA00);
    } else if (ClassicDither.hasFailed()) {
      drawCenteredString(
          graphics,
          font,
          Component.translatable("cbbg.config.status.disabled_render_error"),
          cx,
          top + CbbgConfigWidgets.CARD_HEIGHT - 36,
          0xFFFF5555);
    } else if (ClassicFramebuffers.hasDetectedNoFloatFormats()) {
      drawCenteredString(
          graphics,
          font,
          Component.translatable("cbbg.config.status.no_float_formats"),
          cx,
          top + CbbgConfigWidgets.CARD_HEIGHT - 36,
          0xFFFFAA00);
    } else if (CbbgConfig.get().mode() == CbbgConfig.Mode.DISABLED) {
      drawCenteredString(
          graphics,
          font,
          Component.translatable("cbbg.config.status.mode_disabled"),
          cx,
          top + CbbgConfigWidgets.CARD_HEIGHT - 36,
          0xFFAAAAAA);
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
