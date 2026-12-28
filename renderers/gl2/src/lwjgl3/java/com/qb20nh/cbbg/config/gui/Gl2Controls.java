package com.qb20nh.cbbg.config.gui;

import static com.qb20nh.cbbg.config.gui.CbbgConfigScreen.modeLabel;
import static com.qb20nh.cbbg.config.gui.CbbgConfigScreen.text;
import static com.qb20nh.cbbg.config.gui.CbbgConfigScreen.toggle;

import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.config.gui.CbbgConfigScreen.ActionButton;
import com.qb20nh.cbbg.config.gui.CbbgConfigScreen.SeedField;
import com.qb20nh.cbbg.config.gui.Gl2Settings.Setting;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/** Shared 1.16.5 layout and callbacks for the two sets of Minecraft widget mappings. */
@NullMarked
final class Gl2Controls {
  private Runnable refreshControls = () -> {};

  private @Nullable SeedField seed;

  int init(CbbgConfigScreen screen, int width, int height) {
    Minecraft.getInstance().keyboardHandler.setSendRepeatsToGui(true);
    screen.tips.clear();
    int top = (height - 220) / 2;
    seed = populate(screen, width / 2 - 100, top + 19, seed);
    return top;
  }

  void tick() {
    if (seed != null) seed.tick();
  }

  void removed() {
    Minecraft.getInstance().keyboardHandler.setSendRepeatsToGui(false);
  }

  enum Status {
    FAILED("status.disabled_render_error", 0xFF5555),
    DISABLED("status.mode_disabled", 0xAAAAAA);

    final String key;
    final int color;

    Status(String key, int color) {
      this.key = key;
      this.color = color;
    }
  }

  static @Nullable Status status() {
    if (CbbgConfigScreen.renderer().hasFailed()) return Status.FAILED;
    return CbbgConfig.get().mode() == CbbgConfig.Mode.DISABLED ? Status.DISABLED : null;
  }

  private static void confirmGeneration(CbbgConfigScreen screen) {
    CbbgConfig config = CbbgConfig.get();
    CbbgConfigScreen.showConfirmation(
        confirmed -> {
          if (confirmed) CbbgConfigScreen.renderer().regenerate();
          Minecraft.getInstance().setScreen(screen);
        },
        text("confirm.regenerate_stbn.title"),
        text(
            "confirm.regenerate_stbn.message",
            config.stbnSize(),
            config.stbnDepth(),
            config.stbnSeed()));
  }

  private static final class Slider extends CbbgConfigScreen.SliderBase {
    private final Setting setting;

    Slider(int x, int y, int width, Setting setting) {
      super(x, y, width, setting);
      this.setting = setting;
      updateMessage();
    }

    @Override
    protected void updateMessage() {
      setMessage(CbbgConfigScreen.label(setting.label, setting.display(value)));
    }

    @Override
    protected void applyValue() {
      setting.apply(value);
    }
  }

  private SeedField populate(CbbgConfigScreen screen, int x, int y, @Nullable SeedField previous) {
    CbbgConfig config = CbbgConfig.get();
    ActionButton mode =
        new ActionButton(
            x,
            y,
            200,
            20,
            modeLabel(),
            b -> {
              Gl2Settings.cycleMode();
              b.setMessage(modeLabel());
              refreshControls.run();
            });
    screen.control(mode, null);
    screen.control(new Slider(x, y + 24, 200, Setting.STRENGTH), "strength");
    screen.control(new Slider(x, y + 48, 98, Setting.SIZE), "stbn_size");
    screen.control(new Slider(x + 102, y + 48, 98, Setting.DEPTH), "stbn_depth");
    SeedField field = screen.new SeedField(x + 40, y + 72);
    field.setMaxLength(32);
    field.setValue(previous == null ? Long.toString(config.stbnSeed()) : previous.getValue());
    screen.control(field, "stbn_seed");
    ActionButton generate =
        new ActionButton(
            x, y + 96, 200, 20, text("button.generate_stbn"), b -> confirmGeneration(screen));
    screen.control(generate, "generate_stbn");
    field.setResponder(
        value -> {
          Long parsed = Gl2Settings.parseSeed(value);
          if (parsed != null) CbbgConfig.setStbnSeed(parsed);
          field.setTextColor(parsed == null ? 0xFF5555 : 0xE0E0E0);
          generate.active = parsed != null;
        });
    screen.control(
        new ActionButton(
            x,
            y + 120,
            98,
            20,
            toggle("notify.chat", config.notifyChat()),
            b -> {
              CbbgConfig.setNotifyChat(!CbbgConfig.get().notifyChat());
              b.setMessage(toggle("notify.chat", CbbgConfig.get().notifyChat()));
            }),
        null);
    screen.control(
        new ActionButton(
            x + 102,
            y + 120,
            98,
            20,
            toggle("notify.toast", config.notifyToast()),
            b -> {
              CbbgConfig.setNotifyToast(!CbbgConfig.get().notifyToast());
              b.setMessage(toggle("notify.toast", CbbgConfig.get().notifyToast()));
            }),
        null);
    ActionButton done =
        new ActionButton(x, y + 164, 200, 20, text("button.done"), b -> screen.onClose());
    screen.control(done, null);
    refreshControls = () -> refresh(screen, mode, done, generate, field);
    refreshControls.run();
    return field;
  }

  private static void refresh(
      CbbgConfigScreen screen,
      ActionButton mode,
      ActionButton done,
      ActionButton generate,
      SeedField field) {
    Status status = status();
    boolean editable = status == null;
    screen.setControlsActive(editable);
    mode.active = status != Status.FAILED;
    done.active = true;
    field.setEditable(editable);
    boolean valid = Gl2Settings.parseSeed(field.getValue()) != null;
    field.setTextColor(valid ? 0xE0E0E0 : 0xFF5555);
    generate.active = editable && valid;
    screen.tips.put(mode, "mode.tooltip." + CbbgConfig.get().mode().getSerializedName());
  }
}
