package com.qb20nh.cbbg.config.gui;

import static com.qb20nh.cbbg.config.gui.CbbgConfigScreen.modeLabel;
import static com.qb20nh.cbbg.config.gui.CbbgConfigScreen.text;
import static com.qb20nh.cbbg.config.gui.CbbgConfigScreen.toggle;

import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.config.gui.CbbgConfigScreen.ActionButton;
import com.qb20nh.cbbg.config.gui.CbbgConfigScreen.SeedField;
import com.qb20nh.cbbg.config.gui.Gl2Settings.Setting;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/** Shared 1.16.5 layout and callbacks for the two sets of Minecraft widget mappings. */
@NullMarked
final class Gl2Controls {
  private Runnable refreshControls = () -> {};

  SeedField populate(CbbgConfigScreen screen, int x, int y, @Nullable SeedField previous) {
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
    screen.control(new CbbgConfigScreen.Slider(x, y + 24, 200, Setting.STRENGTH), "strength");
    screen.control(new CbbgConfigScreen.Slider(x, y + 48, 98, Setting.SIZE), "stbn_size");
    screen.control(new CbbgConfigScreen.Slider(x + 102, y + 48, 98, Setting.DEPTH), "stbn_depth");
    SeedField field = screen.new SeedField(x + 40, y + 72);
    field.setMaxLength(32);
    field.setValue(previous == null ? Long.toString(config.stbnSeed()) : previous.getValue());
    screen.control(field, "stbn_seed");
    ActionButton generate =
        new ActionButton(
            x, y + 96, 200, 20, text("button.generate_stbn"), b -> screen.confirmGeneration());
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
    boolean failed = screen.failed();
    boolean editable = !failed && CbbgConfig.get().mode() != CbbgConfig.Mode.DISABLED;
    screen.setControlsActive(editable);
    mode.active = !failed;
    done.active = true;
    field.setEditable(editable);
    boolean valid = Gl2Settings.parseSeed(field.getValue()) != null;
    field.setTextColor(valid ? 0xE0E0E0 : 0xFF5555);
    generate.active = editable && valid;
    screen.tips.put(mode, "mode.tooltip." + CbbgConfig.get().mode().getSerializedName());
  }
}
