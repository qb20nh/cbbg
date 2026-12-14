package com.qb20nh.cbbg.config.gui;

import com.mojang.blaze3d.vertex.PoseStack;
import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.config.gui.Gl2Settings.Setting;
import com.qb20nh.cbbg.render.FabricDither;
import com.qb20nh.cbbg.render.Gl2Dither;
import it.unimi.dsi.fastutil.booleans.BooleanConsumer;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TranslatableComponent;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@NullMarked
public final class CbbgConfigScreen extends Screen {
  private final @Nullable Screen parent;
  final Map<AbstractWidget, String> tips = new HashMap<>();
  private final Gl2Controls controls = new Gl2Controls();
  private int top;

  public CbbgConfigScreen(@Nullable Screen parent) {
    super(text("title"));
    this.parent = parent;
  }

  static Component text(String key, Object... args) {
    return new TranslatableComponent("cbbg.config." + key, args);
  }

  static Component label(String key, Object value) {
    return text("labeled_value", text(key), value);
  }

  static Component toggle(String key, boolean enabled) {
    return label(key, new TranslatableComponent(enabled ? "options.on" : "options.off"));
  }

  static Component modeLabel() {
    return label(
        "mode",
        new TranslatableComponent("cbbg.mode." + CbbgConfig.get().mode().getSerializedName()));
  }

  void control(AbstractWidget widget, @Nullable String tooltip) {
    addButton(widget);
    if (tooltip != null) tips.put(widget, "tooltip." + tooltip);
  }

  @Override
  protected void init() {
    top = controls.init(this, width, height);
  }

  void setControlsActive(boolean active) {
    for (AbstractWidget widget : buttons) widget.active = active;
  }

  static Gl2Dither renderer() {
    return FabricDither.renderer();
  }

  static void showConfirmation(BooleanConsumer callback, Component title, Component message) {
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
  public void render(PoseStack stack, int mouseX, int mouseY, float delta) {
    renderBackground(stack);
    drawCenteredString(stack, font, title, width / 2, top, 0xFFFFFF);
    font.draw(stack, text("seed.label"), width / 2 - 100, top + 97, 0xAAAAAA);
    Gl2Controls.Status status = Gl2Controls.status();
    if (status != null) {
      drawCenteredString(stack, font, text(status.key), width / 2, top + 167, status.color);
    }
    super.render(stack, mouseX, mouseY, delta);
    for (Map.Entry<AbstractWidget, String> tip : tips.entrySet()) {
      if (tip.getKey().isMouseOver(mouseX, mouseY)) {
        renderTooltip(
            stack, font.split(text(tip.getValue()), Math.min(240, width - 24)), mouseX, mouseY);
        break;
      }
    }
  }

  static final class ActionButton extends Button {
    ActionButton(int x, int y, int width, int height, Component label, Consumer<Button> press) {
      super(x, y, width, height, label, press::accept);
    }
  }

  final class SeedField extends EditBox {
    SeedField(int x, int y) {
      super(CbbgConfigScreen.this.font, x, y, 160, 20, text("seed.label"));
    }
  }

  abstract static class SliderBase extends AbstractSliderButton {
    SliderBase(int x, int y, int width, Setting setting) {
      super(x, y, width, 20, text(setting.label), setting.position(CbbgConfig.get()));
    }
  }
}
