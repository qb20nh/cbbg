package com.qb20nh.cbbg.config.gui;

import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.render.ForgeDither;
import cpw.mods.fml.client.config.ConfigGuiType;
import cpw.mods.fml.client.config.DummyConfigElement;
import cpw.mods.fml.client.config.GuiConfig;
import cpw.mods.fml.client.config.GuiConfigEntries;
import cpw.mods.fml.client.config.IConfigElement;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiYesNo;
import net.minecraft.client.gui.GuiYesNoCallback;
import net.minecraft.client.resources.I18n;

/** Uses Forge's native scrolling, reset and undo controls. */
public final class ForgeConfigScreen extends GuiConfig implements GuiYesNoCallback {
  public ForgeConfigScreen(GuiScreen parent) {
    super(parent, elements(), "cbbg", false, false, "CBBG");
  }

  private static List<IConfigElement> elements() {
    List<IConfigElement> elements = new ArrayList<>();
    elements.add(new Value<>(LegacySetting.mode(), ConfigGuiType.STRING));
    elements.add(new Value<>(LegacySetting.strength(), ConfigGuiType.DOUBLE));
    elements.add(new Value<>(LegacySetting.size(), ConfigGuiType.STRING));
    elements.add(new Value<>(LegacySetting.depth(), ConfigGuiType.STRING));
    elements.add(new Value<>(LegacySetting.seed(), ConfigGuiType.STRING));
    elements.add(new Value<>(LegacySetting.notifyChat(), ConfigGuiType.BOOLEAN));
    elements.add(
        new DummyConfigElement.DummyCategoryElement(
            "generate", "cbbg.config.button.generate_stbn", GenerateEntry.class) {
          @Override
          public String getComment() {
            return I18n.format("cbbg.config.tooltip.generate_stbn");
          }
        });
    return elements;
  }

  private boolean canGenerate() {
    return editable("generate") && ((SeedEntry) entryList.listEntries.get(4)).valid();
  }

  private boolean editable(String name) {
    if (ForgeDither.renderer().hasFailed()) return false;
    if (name.equals("mode")) return true;
    Object mode =
        entryList == null || entryList.listEntries.isEmpty()
            ? CbbgConfig.get().mode().getSerializedName()
            : entryList.listEntries.get(0).getCurrentValue();
    return !"disabled".equals(mode);
  }

  public static final class ChoiceEntry extends GuiConfigEntries.ButtonEntry {
    private final Object before;
    private Object current;

    public ChoiceEntry(GuiConfig screen, GuiConfigEntries entries, IConfigElement<?> element) {
      super(screen, entries, element);
      before = current = element.get();
      updateValueButtonText();
    }

    @Override
    public boolean enabled() {
      return ((ForgeConfigScreen) owningScreen).editable(configElement.getName());
    }

    @Override
    public void updateValueButtonText() {
      String value = String.valueOf(current);
      String name = configElement.getName();
      btnValue.displayString = I18n.format(name.equals("mode") ? "cbbg.mode." + value : value);
      if (name.equals("mode")) {
        toolTip =
            mc.fontRenderer.listFormattedStringToWidth(
                I18n.format("cbbg.config.mode.tooltip." + value), 300);
      }
    }

    @Override
    public void valueButtonPressed(int index) {
      if (!enabled()) return;
      if (current instanceof Boolean) current = !((Boolean) current);
      else {
        List<String> choices = java.util.Arrays.asList(configElement.getValidValues());
        current = choices.get((choices.indexOf(current) + 1) % choices.size());
      }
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

  public static final class StrengthEntry extends GuiConfigEntries.DoubleEntry {
    public StrengthEntry(GuiConfig screen, GuiConfigEntries entries, IConfigElement<?> element) {
      super(screen, entries, element);
    }

    @Override
    public boolean enabled() {
      return ((ForgeConfigScreen) owningScreen).editable("strength");
    }
  }

  private GuiScreen confirmation() {
    String seed = entryList.listEntries.get(4).getCurrentValue().toString();
    return new GuiYesNo(
        this,
        I18n.format("cbbg.config.confirm.regenerate_stbn.title"),
        I18n.format(
            "cbbg.config.confirm.regenerate_stbn.message",
            entryList.listEntries.get(2).getCurrentValue(),
            entryList.listEntries.get(3).getCurrentValue(),
            seed.isEmpty() ? "0" : seed),
        0);
  }

  @Override
  public void confirmClicked(boolean confirmed, int id) {
    if (confirmed && id == 0 && canGenerate()) {
      entryList.saveConfigElements();
      ForgeDither.renderer().regenerate();
      needsRefresh = true;
    }
    mc.displayGuiScreen(this);
  }

  public static final class GenerateEntry extends GuiConfigEntries.CategoryEntry {
    public GenerateEntry(GuiConfig screen, GuiConfigEntries entries, IConfigElement<?> element) {
      super(screen, entries, element);
    }

    @Override
    protected GuiScreen buildChildScreen() {
      return null;
    }

    @Override
    public boolean enabled() {
      return ((ForgeConfigScreen) owningScreen).canGenerate();
    }

    @Override
    public boolean mousePressed(int index, int x, int y, int button, int relativeX, int relativeY) {
      if (!enabled()) return false;
      childScreen = ((ForgeConfigScreen) owningScreen).confirmation();
      return super.mousePressed(index, x, y, button, relativeX, relativeY);
    }
  }

  private static final class Value<T> extends DummyConfigElement<T> {
    private final LegacySetting<T> setting;

    Value(LegacySetting<T> setting, ConfigGuiType type) {
      super(
          setting.name,
          setting.defaultValue,
          type,
          setting.key,
          setting.choices,
          null,
          setting.min,
          setting.max);
      this.setting = setting;
      if (setting.choices != null || type == ConfigGuiType.BOOLEAN)
        setConfigEntryClass(ChoiceEntry.class);
      else if (type == ConfigGuiType.DOUBLE) setConfigEntryClass(StrengthEntry.class);
      else setConfigEntryClass(SeedEntry.class);
    }

    @Override
    public Object get() {
      return setting.read.get();
    }

    @Override
    public String getComment() {
      return I18n.format(setting.tooltip());
    }

    @Override
    public void set(T value) {
      setting.write.accept(value);
    }

    @Override
    public boolean isDefault() {
      return getDefault().equals(get());
    }

    @Override
    public void setToDefault() {
      setting.write.accept(setting.defaultValue);
    }
  }

  public static final class SeedEntry extends GuiConfigEntries.StringEntry {
    public SeedEntry(GuiConfig screen, GuiConfigEntries entries, IConfigElement<?> element) {
      super(screen, entries, element);
    }

    @Override
    public boolean enabled() {
      return ((ForgeConfigScreen) owningScreen).editable("seed");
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
      // Forge's default StringEntry resets invalid text to the default.
      // Keep the previous seed instead, including on signed-long overflow.
      isValidValue = valid();
      return isValidValue && super.saveConfigElement();
    }
  }
}
