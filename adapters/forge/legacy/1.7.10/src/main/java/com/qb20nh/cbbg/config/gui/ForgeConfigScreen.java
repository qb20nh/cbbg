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
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Supplier;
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
    elements.add(
        new Value<String>(
            "mode",
            "enabled",
            ConfigGuiType.STRING,
            () -> CbbgConfig.get().mode().getSerializedName(),
            value -> CbbgConfig.setMode(CbbgConfig.Mode.valueOf(value.toUpperCase(Locale.ROOT))),
            new String[] {"enabled", "demo", "disabled"},
            null,
            null));
    elements.add(
        new Value<Double>(
            "strength",
            1.0,
            ConfigGuiType.DOUBLE,
            () -> (double) CbbgConfig.get().strength(),
            value -> CbbgConfig.setStrength(value.floatValue()),
            null,
            0.5,
            4.0));
    elements.add(
        new Value<String>(
            "size",
            "128",
            ConfigGuiType.STRING,
            () -> Integer.toString(CbbgConfig.get().stbnSize()),
            value -> CbbgConfig.setStbnSize(Integer.parseInt(value)),
            new String[] {"16", "32", "64", "128", "256"},
            null,
            null));
    elements.add(
        new Value<String>(
            "depth",
            "64",
            ConfigGuiType.STRING,
            () -> Integer.toString(CbbgConfig.get().stbnDepth()),
            value -> CbbgConfig.setStbnDepth(Integer.parseInt(value)),
            new String[] {"8", "16", "32", "64", "128"},
            null,
            null));
    Value<String> seed =
        new Value<>(
            "seed",
            "0",
            ConfigGuiType.STRING,
            () -> Long.toString(CbbgConfig.get().stbnSeed()),
            value -> CbbgConfig.setStbnSeed(value.isEmpty() ? 0 : Long.parseLong(value)),
            null,
            null,
            null);
    seed.setConfigEntryClass(SeedEntry.class);
    elements.add(seed);
    elements.add(
        new Value<Boolean>(
            "notify_chat",
            true,
            ConfigGuiType.BOOLEAN,
            () -> CbbgConfig.get().notifyChat(),
            CbbgConfig::setNotifyChat,
            null,
            null,
            null));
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
    private final Supplier<T> read;
    private final Consumer<T> write;
    private final T defaultValue;

    Value(
        String name,
        T defaultValue,
        ConfigGuiType type,
        Supplier<T> read,
        Consumer<T> write,
        String[] choices,
        T min,
        T max) {
      super(name, defaultValue, type, languageKey(name), choices, null, min, max);
      this.read = read;
      this.write = write;
      this.defaultValue = defaultValue;
      if (choices != null) setConfigEntryClass(ChoiceEntry.class);
      else if (type == ConfigGuiType.DOUBLE) setConfigEntryClass(StrengthEntry.class);
      else if (type == ConfigGuiType.BOOLEAN) setConfigEntryClass(ChoiceEntry.class);
    }

    private static String languageKey(String name) {
      if (name.equals("mode")) return "cbbg.config.mode";
      if (name.equals("notify_chat")) return "cbbg.config.notify.chat";
      return "cbbg.config." + name + ".label";
    }

    @Override
    public Object get() {
      return read.get();
    }

    @Override
    public String getComment() {
      String name = getName();
      if (name.equals("mode"))
        return I18n.format(
            "cbbg.config.mode.tooltip." + CbbgConfig.get().mode().getSerializedName());
      if (name.equals("size") || name.equals("depth") || name.equals("seed")) {
        return I18n.format("cbbg.config.tooltip.stbn_" + name);
      }
      if (name.equals("strength")) return I18n.format("cbbg.config.tooltip.strength");
      return I18n.format(getLanguageKey());
    }

    @Override
    public void set(T value) {
      write.accept(value);
    }

    @Override
    public boolean isDefault() {
      return getDefault().equals(get());
    }

    @Override
    public void setToDefault() {
      write.accept(defaultValue);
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
      String value = textFieldValue.getText();
      if (value.isEmpty()) return true;
      if (!value.matches("-?[0-9]+")) return false;
      try {
        Long.parseLong(value);
        return true;
      } catch (NumberFormatException invalid) {
        return false;
      }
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
