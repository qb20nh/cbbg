package com.qb20nh.cbbg.config.gui;

import com.mojang.blaze3d.matrix.MatrixStack;
import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.config.gui.Gl2Settings.Setting;
import com.qb20nh.cbbg.render.ForgeDither;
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
  private @Nullable SeedField seed;
  private int top;

  public CbbgConfigScreen(@Nullable Screen parent) {
    super(text("title"));
    this.parent = parent;
  }

  static ITextComponent text(String key, Object... args) {
    return new TranslationTextComponent("cbbg.config." + key, args);
  }

  private static ITextComponent label(String key, Object value) {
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
    Minecraft.getInstance().keyboardHandler.setSendRepeatsToGui(true);
    tips.clear();
    top = (height - 220) / 2;
    seed = new Gl2Controls().populate(this, width / 2 - 100, top + 19, seed);
  }

  void setControlsActive(boolean active) {
    for (Widget widget : buttons) widget.active = active;
  }

  boolean failed() {
    return ForgeDither.renderer().hasFailed();
  }

  void confirmGeneration() {
    CbbgConfig config = CbbgConfig.get();
    Minecraft client = Minecraft.getInstance();
    client.setScreen(
        new ConfirmScreen(
            confirmed -> {
              if (confirmed) ForgeDither.renderer().regenerate();
              client.setScreen(this);
            },
            text("confirm.regenerate_stbn.title"),
            text(
                "confirm.regenerate_stbn.message",
                config.stbnSize(),
                config.stbnDepth(),
                config.stbnSeed())));
  }

  @Override
  public void tick() {
    if (seed != null) seed.tick();
  }

  @Override
  public void removed() {
    Minecraft.getInstance().keyboardHandler.setSendRepeatsToGui(false);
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
    if (failed()) {
      drawCenteredString(
          stack, font, text("status.disabled_render_error"), width / 2, top + 167, 0xFF5555);
    } else if (CbbgConfig.get().mode() == CbbgConfig.Mode.DISABLED) {
      drawCenteredString(stack, font, text("status.mode_disabled"), width / 2, top + 167, 0xAAAAAA);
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

  static final class Slider extends AbstractSlider {
    private final Setting setting;

    Slider(int x, int y, int width, Setting setting) {
      super(x, y, width, 20, text(setting.label), setting.position(CbbgConfig.get()));
      this.setting = setting;
      updateMessage();
    }

    @Override
    protected void updateMessage() {
      setMessage(label(setting.label, setting.display(value)));
    }

    @Override
    protected void applyValue() {
      setting.apply(value);
    }
  }
}
