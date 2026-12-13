package com.qb20nh.cbbg.config.gui;

import com.mojang.blaze3d.matrix.MatrixStack;
import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.render.ForgeDither;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.DoubleConsumer;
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
  private final Map<Widget, String> tips = new HashMap<>();
  private @Nullable TextFieldWidget seed;
  private int top;
  private Runnable refreshControls = () -> {};

  public CbbgConfigScreen(@Nullable Screen parent) {
    super(text("title"));
    this.parent = parent;
  }

  private static ITextComponent text(String key, Object... args) {
    return new TranslationTextComponent("cbbg.config." + key, args);
  }

  private static ITextComponent label(String key, Object value) {
    return text("labeled_value", text(key), value);
  }

  private static ITextComponent toggle(String key, boolean enabled) {
    return label(key, new TranslationTextComponent(enabled ? "options.on" : "options.off"));
  }

  private static ITextComponent modeLabel() {
    return label(
        "mode",
        new TranslationTextComponent("cbbg.mode." + CbbgConfig.get().mode().getSerializedName()));
  }

  private void control(Widget widget, String tooltip) {
    addButton(widget);
    tips.put(widget, "tooltip." + tooltip);
  }

  @Override
  protected void init() {
    Minecraft.getInstance().keyboardHandler.setSendRepeatsToGui(true);
    tips.clear();
    top = (height - 220) / 2;
    int x = width / 2 - 100;
    int y = top + 19;
    CbbgConfig config = CbbgConfig.get();
    Button mode =
        new Button(
            x,
            y,
            200,
            20,
            modeLabel(),
            b -> {
              switch (CbbgConfig.get().mode()) {
                case ENABLED:
                  CbbgConfig.setMode(CbbgConfig.Mode.DISABLED);
                  break;
                case DISABLED:
                  CbbgConfig.setMode(CbbgConfig.Mode.DEMO);
                  break;
                case DEMO:
                  CbbgConfig.setMode(CbbgConfig.Mode.ENABLED);
                  break;
              }
              b.setMessage(modeLabel());
              refreshControls.run();
            });
    addButton(mode);
    control(
        new Slider(
            x,
            y + 24,
            200,
            "strength",
            0.5,
            4,
            config.strength(),
            false,
            v -> CbbgConfig.setStrength((float) v)),
        "strength");
    control(
        new Slider(
            x,
            y + 48,
            98,
            "size",
            4,
            8,
            Integer.numberOfTrailingZeros(config.stbnSize()),
            true,
            v -> CbbgConfig.setStbnSize((int) v)),
        "stbn_size");
    control(
        new Slider(
            x + 102,
            y + 48,
            98,
            "depth",
            3,
            7,
            Integer.numberOfTrailingZeros(config.stbnDepth()),
            true,
            v -> CbbgConfig.setStbnDepth((int) v)),
        "stbn_depth");
    TextFieldWidget field = new TextFieldWidget(font, x + 40, y + 72, 160, 20, text("seed.label"));
    field.setMaxLength(32);
    field.setValue(seed == null ? Long.toString(config.stbnSeed()) : seed.getValue());
    seed = field;
    control(field, "stbn_seed");
    Button generate =
        new Button(x, y + 96, 200, 20, text("button.generate_stbn"), b -> confirmGeneration());
    control(generate, "generate_stbn");
    field.setResponder(
        value -> {
          Long parsed = parseSeed(value);
          if (parsed != null) CbbgConfig.setStbnSeed(parsed);
          field.setTextColor(parsed == null ? 0xFF5555 : 0xE0E0E0);
          generate.active = parsed != null;
        });
    addButton(
        new Button(
            x,
            y + 120,
            98,
            20,
            toggle("notify.chat", config.notifyChat()),
            b -> {
              CbbgConfig.setNotifyChat(!CbbgConfig.get().notifyChat());
              b.setMessage(toggle("notify.chat", CbbgConfig.get().notifyChat()));
            }));
    addButton(
        new Button(
            x + 102,
            y + 120,
            98,
            20,
            toggle("notify.toast", config.notifyToast()),
            b -> {
              CbbgConfig.setNotifyToast(!CbbgConfig.get().notifyToast());
              b.setMessage(toggle("notify.toast", CbbgConfig.get().notifyToast()));
            }));
    Button done = addButton(new Button(x, y + 164, 200, 20, text("button.done"), b -> onClose()));
    refreshControls = () -> refresh(mode, done, generate, field);
    refreshControls.run();
  }

  private static @Nullable Long parseSeed(String value) {
    try {
      return value.isEmpty() ? 0L : Long.parseLong(value);
    } catch (NumberFormatException invalid) {
      return null;
    }
  }

  private void refresh(Button mode, Button done, Button generate, TextFieldWidget field) {
    boolean failed = ForgeDither.renderer().hasFailed();
    boolean editable = !failed && CbbgConfig.get().mode() != CbbgConfig.Mode.DISABLED;
    for (Widget widget : buttons) widget.active = editable;
    mode.active = !failed;
    done.active = true;
    field.setEditable(editable);
    boolean valid = parseSeed(field.getValue()) != null;
    field.setTextColor(valid ? 0xE0E0E0 : 0xFF5555);
    generate.active = editable && valid;
    tips.put(mode, "mode.tooltip." + CbbgConfig.get().mode().getSerializedName());
  }

  private void confirmGeneration() {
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
    if (ForgeDither.renderer().hasFailed()) {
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

  private static final class Slider extends AbstractSlider {
    private final String key;
    private final double min;
    private final double max;
    private final boolean power;
    private final DoubleConsumer setter;

    Slider(
        int x,
        int y,
        int width,
        String key,
        double min,
        double max,
        double current,
        boolean power,
        DoubleConsumer setter) {
      super(x, y, width, 20, text(key + ".label"), (current - min) / (max - min));
      this.key = key;
      this.min = min;
      this.max = max;
      this.power = power;
      this.setter = setter;
      updateMessage();
    }

    private double setting() {
      double current = min + value * (max - min);
      return power ? 1 << (int) Math.round(current) : current;
    }

    @Override
    protected void updateMessage() {
      setMessage(
          label(
              key + ".label",
              power
                  ? Integer.toString((int) setting())
                  : String.format(Locale.ROOT, "%.2f", setting())));
    }

    @Override
    protected void applyValue() {
      setter.accept(setting());
    }
  }
}
