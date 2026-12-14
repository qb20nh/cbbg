package com.qb20nh.cbbg.config.gui;

import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.config.gui.ForgeConfigScreen.EntryArgs;
import com.qb20nh.cbbg.render.ForgeDither;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiYesNo;
import net.minecraft.client.resources.I18n;

/** Behavior shared by the cpw.mods and net.minecraftforge config widgets. */
final class LegacyControls {
  private LegacyControls() {}

  static void bindEntry(ForgeConfigScreen.Value<?> value) {
    switch (value.getType()) {
      case BOOLEAN:
        value.setConfigEntryClass(ForgeConfigScreen.ChoiceEntry.class);
        break;
      case DOUBLE:
        value.setConfigEntryClass(ForgeConfigScreen.StrengthEntry.class);
        break;
      default:
        value.setConfigEntryClass(
            value.getValidValues() == null
                ? ForgeConfigScreen.SeedEntry.class
                : ForgeConfigScreen.ChoiceEntry.class);
    }
  }

  static void confirmGeneration(ForgeConfigScreen screen, boolean confirmed, int id) {
    if (confirmed && id == 0 && canGenerate(screen)) {
      screen.entryList.saveConfigElements();
      ForgeDither.renderer().regenerate();
      screen.needsRefresh = true;
    }
  }

  private static boolean canGenerate(ForgeConfigScreen screen) {
    return editable(screen, "generate") && ((Seed) screen.entryList.listEntries.get(4)).valid();
  }

  static boolean editable(ForgeConfigScreen screen, String name) {
    if (ForgeDither.renderer().hasFailed()) return false;
    if (name.equals("mode")) return true;
    Object mode =
        screen.entryList == null || screen.entryList.listEntries.isEmpty()
            ? CbbgConfig.get().mode().getSerializedName()
            : screen.entryList.listEntries.get(0).getCurrentValue();
    return !"disabled".equals(mode);
  }

  private static GuiScreen confirmation(ForgeConfigScreen screen) {
    String seed = screen.entryList.listEntries.get(4).getCurrentValue().toString();
    return new GuiYesNo(
        screen,
        I18n.format("cbbg.config.confirm.regenerate_stbn.title"),
        I18n.format(
            "cbbg.config.confirm.regenerate_stbn.message",
            screen.entryList.listEntries.get(2).getCurrentValue(),
            screen.entryList.listEntries.get(3).getCurrentValue(),
            seed.isEmpty() ? "0" : seed),
        0);
  }

  abstract static class Choice extends ForgeConfigScreen.ChoiceButtonBase {
    private final Object before;
    private Object current;

    Choice(EntryArgs args) {
      super(args);
      before = current = args.element.get();
      updateValueButtonText();
    }

    @Override
    public boolean enabled() {
      return editable((ForgeConfigScreen) owningScreen, configElement.getName());
    }

    @Override
    public void updateValueButtonText() {
      String name = configElement.getName();
      btnValue.displayString = I18n.format(LegacySetting.choiceKey(name, current));
      if (name.equals("mode")) {
        toolTip =
            mc.fontRenderer.listFormattedStringToWidth(
                I18n.format("cbbg.config.mode.tooltip." + current), 300);
      }
    }

    @Override
    public void valueButtonPressed(int index) {
      if (!enabled()) return;
      current = LegacySetting.nextChoice(current, configElement.getValidValues());
      updateValueButtonText();
    }

    @Override
    public boolean isDefault() {
      return current.equals(configElement.getDefault());
    }

    @Override
    public boolean isChanged() {
      return !current.equals(before);
    }

    @Override
    public Object getCurrentValue() {
      return current;
    }

    @Override
    public Object[] getCurrentValues() {
      return new Object[] {current};
    }

    @Override
    public void setToDefault() {
      if (enabled()) {
        current = configElement.getDefault();
        updateValueButtonText();
      }
    }

    @Override
    public void undoChanges() {
      if (enabled()) {
        current = before;
        updateValueButtonText();
      }
    }

    @Override
    public boolean saveConfigElement() {
      if (enabled() && isChanged()) configElement.set(current);
      return false;
    }
  }

  abstract static class Generate extends ForgeConfigScreen.GenerateCategoryBase {
    Generate(EntryArgs args) {
      super(args);
    }

    @Override
    protected GuiScreen buildChildScreen() {
      return null;
    }

    @Override
    public boolean enabled() {
      return canGenerate((ForgeConfigScreen) owningScreen);
    }

    @Override
    public boolean mousePressed(int index, int x, int y, int button, int relativeX, int relativeY) {
      if (!enabled()) return false;
      childScreen = confirmation((ForgeConfigScreen) owningScreen);
      return super.mousePressed(index, x, y, button, relativeX, relativeY);
    }
  }

  abstract static class Seed extends ForgeConfigScreen.SeedTextBase {
    Seed(EntryArgs args) {
      super(args);
    }

    @Override
    public boolean enabled() {
      return editable((ForgeConfigScreen) owningScreen, "seed");
    }

    private boolean valid() {
      return LegacySetting.validSeed(textFieldValue.getText());
    }

    @Override
    public void keyTyped(char character, int key) {
      super.keyTyped(character, key);
      isValidValue = valid();
    }

    @Override
    public boolean saveConfigElement() {
      // Forge's default SeedTextBase resets invalid text to the default.
      // Keep the previous seed instead, including on signed-long overflow.
      isValidValue = valid();
      return isValidValue && super.saveConfigElement();
    }
  }
}
