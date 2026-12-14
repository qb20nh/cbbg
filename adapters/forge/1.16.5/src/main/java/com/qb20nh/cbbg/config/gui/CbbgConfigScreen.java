package com.qb20nh.cbbg.config.gui;

import com.mojang.blaze3d.matrix.MatrixStack;
import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.config.gui.Gl2Settings.Setting;
import com.qb20nh.cbbg.render.ForgeDither;
import com.qb20nh.cbbg.render.Gl2Dither;
import it.unimi.dsi.fastutil.booleans.BooleanConsumer;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screen.ConfirmScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.AbstractSlider;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.gui.widget.Widget;
import net.minecraft.client.gui.widget.button.Button;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.util.text.TranslationTextComponent;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@NullMarked
public final class CbbgConfigScreen extends Screen {
  private final @Nullable Screen parent;
  final Map<Widget, String> tips = new HashMap<>();
  private final Gl2Controls controls = new Gl2Controls();
  private int top;

  public CbbgConfigScreen(@Nullable Screen parent) {
    super(text("title"));
    this.parent = parent;
  }

  static ITextComponent text(String key, Object... args) {
    return new TranslationTextComponent("cbbg.config." + key, args);
  }

  static ITextComponent label(String key, Object value) {
    return text("labeled_value", text(key), value);
  }

  static ITextComponent toggle(String key, boolean enabled) {
    return label(key, new TranslationTextComponent(enabled ? "options.on" : "options.off"));
  }

  static ITextComponent modeLabel() {
    return label(
        "mode",
        new TranslationTextComponent("cbbg.mode." + CbbgConfig.get().mode().getSerializedName()));
  }

  void control(Widget widget, @Nullable String tooltip) {
    addButton(widget);
    if (tooltip != null) tips.put(widget, "tooltip." + tooltip);
  }

  @Override
  protected void init() {
    top = controls.init(this, width, height);
  }

  void setControlsActive(boolean active) {
    for (Widget widget : buttons) widget.active = active;
  }

  static Gl2Dither renderer() {
    return ForgeDither.renderer();
  }

  static void showConfirmation(
      BooleanConsumer callback, ITextComponent title, ITextComponent message) {
    Minecraft.getInstance().setScreen(new ConfirmScreen(callback, title, message));
  }

  @Override
  public void tick() {
    controls.tick();
  }

  @Override
  public void removed() {
    controls.removed();
  }

  @Override
  public void onClose() {
    Minecraft.getInstance().setScreen(parent);
  }

  @Override
  public void render(MatrixStack stack, int mouseX, int mouseY, float delta) {
    renderBackground(stack);
    drawCenteredString(stack, font, title, width / 2, top, 0xFFFFFF);
    font.draw(stack, text("seed.label"), width / 2 - 100, top + 97, 0xAAAAAA);
    Gl2Controls.Status status = Gl2Controls.status();
    if (status != null) {
      drawCenteredString(stack, font, text(status.key), width / 2, top + 167, status.color);
    }
    super.render(stack, mouseX, mouseY, delta);
    for (Map.Entry<Widget, String> tip : tips.entrySet()) {
      if (tip.getKey().isMouseOver(mouseX, mouseY)) {
        renderTooltip(
            stack, font.split(text(tip.getValue()), Math.min(240, width - 24)), mouseX, mouseY);
        break;
      }
    }
  }

  static final class ActionButton extends Button {
    ActionButton(
        int x, int y, int width, int height, ITextComponent label, Consumer<Button> press) {
      super(x, y, width, height, label, press::accept);
    }
  }

  final class SeedField extends TextFieldWidget {
    SeedField(int x, int y) {
      super(CbbgConfigScreen.this.font, x, y, 160, 20, text("seed.label"));
    }
  }

  abstract static class SliderBase extends AbstractSlider {
    SliderBase(int x, int y, int width, Setting setting) {
      super(x, y, width, 20, text(setting.label), setting.position(CbbgConfig.get()));
    }
  }
}
