package com.qb20nh.cbbg.config.gui;

import com.qb20nh.cbbg.render.ForgeDither;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiYesNoCallback;
import net.minecraft.client.resources.I18n;
import net.minecraftforge.fml.client.config.ConfigGuiType;
import net.minecraftforge.fml.client.config.DummyConfigElement;
import net.minecraftforge.fml.client.config.GuiConfig;
import net.minecraftforge.fml.client.config.GuiConfigEntries;
import net.minecraftforge.fml.client.config.IConfigElement;

/** Native Forge scrolling/reset/undo; values are stored only by the shared JSON config. */
public final class ForgeConfigScreen extends GuiConfig implements GuiYesNoCallback {
  public ForgeConfigScreen(GuiScreen parent) {
    super(parent, elements(), "cbbg", false, false, "CBBG");
  }

  private static List<IConfigElement> elements() {
    List<IConfigElement> entries = new ArrayList<>();
    entries.add(new Value<>(LegacySetting.mode(), ConfigGuiType.STRING));
    entries.add(new Value<>(LegacySetting.strength(), ConfigGuiType.DOUBLE));
    entries.add(new Value<>(LegacySetting.size(), ConfigGuiType.STRING));
    entries.add(new Value<>(LegacySetting.depth(), ConfigGuiType.STRING));
    entries.add(new Value<>(LegacySetting.seed(), ConfigGuiType.STRING));
    entries.add(new Value<>(LegacySetting.notifyChat(), ConfigGuiType.BOOLEAN));
    entries.add(new Value<>(LegacySetting.notifyToast(), ConfigGuiType.BOOLEAN));
    entries.add(
        new DummyConfigElement.DummyCategoryElement(
            "generate", "cbbg.config.button.generate_stbn", GenerateEntry.class) {
          @Override
          public String getComment() {
            return I18n.format("cbbg.config.tooltip.generate_stbn");
          }
        });
    return entries;
  }

  @Override
  public void confirmClicked(boolean confirmed, int id) {
    if (confirmed && id == 0 && LegacyControls.canGenerate(this)) {
      entryList.saveConfigElements();
      ForgeDither.renderer().regenerate();
      needsRefresh = true;
    }
    mc.displayGuiScreen(this);
  }

  static final class EntryArgs {
    final GuiConfig screen;
    final GuiConfigEntries entries;
    final IConfigElement element;

    EntryArgs(GuiConfig screen, GuiConfigEntries entries, IConfigElement element) {
      this.screen = screen;
      this.entries = entries;
      this.element = element;
    }
  }

  abstract static class ButtonEntry extends GuiConfigEntries.ButtonEntry {
    ButtonEntry(EntryArgs args) {
      super(args.screen, args.entries, args.element);
    }
  }

  public static final class ChoiceEntry extends LegacyControls.Choice {
    public ChoiceEntry(GuiConfig screen, GuiConfigEntries entries, IConfigElement element) {
      super(new EntryArgs(screen, entries, element));
    }
  }

  abstract static class CategoryEntry extends GuiConfigEntries.CategoryEntry {
    CategoryEntry(EntryArgs args) {
      super(args.screen, args.entries, args.element);
    }
  }

  public static final class GenerateEntry extends LegacyControls.Generate {
    public GenerateEntry(GuiConfig screen, GuiConfigEntries entries, IConfigElement element) {
      super(new EntryArgs(screen, entries, element));
    }
  }

  abstract static class StringEntry extends GuiConfigEntries.StringEntry {
    StringEntry(EntryArgs args) {
      super(args.screen, args.entries, args.element);
    }
  }

  public static final class SeedEntry extends LegacyControls.Seed {
    public SeedEntry(GuiConfig screen, GuiConfigEntries entries, IConfigElement element) {
      super(new EntryArgs(screen, entries, element));
    }
  }

  public static final class StrengthEntry extends GuiConfigEntries.DoubleEntry {
    public StrengthEntry(GuiConfig screen, GuiConfigEntries entries, IConfigElement element) {
      super(screen, entries, element);
    }

    @Override
    public boolean enabled() {
      return LegacyControls.editable((ForgeConfigScreen) owningScreen, "strength");
    }
  }

  private static final class Value<T> extends DummyConfigElement {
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
    @SuppressWarnings("unchecked")
    public void set(Object value) {
      setting.write.accept((T) value);
    }

    @Override
    public boolean isDefault() {
      return getDefault().equals(get());
    }

    @Override
    public void setToDefault() {
      set(getDefault());
    }
  }
}
