package com.qb20nh.cbbg.gametest;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.client.gui.screens.Screen;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/** Exercise the external page registered in the installed Sodium client. */
@NullMarked
public final class SodiumSettingsPage {
  private SodiumSettingsPage() {}

  /** Verify the same settings screen as the loader factory and the exact parent on return. */
  @SuppressWarnings("ReferenceEquality")
  public static void verify(Screen parent, Screen settings, Supplier<@Nullable Screen> current) {
    open(parent);
    Screen opened = Objects.requireNonNull(current.get());
    if (!settings.getClass().isInstance(opened)) {
      throw new AssertionError("Sodium did not open CBBG settings");
    }
    opened.onClose();
    if (current.get() != parent) {
      throw new AssertionError("CBBG settings did not return to the Sodium page's parent");
    }
  }

  @SuppressWarnings("unchecked")
  public static void open(Screen parent) {
    try {
      Object config =
          Objects.requireNonNull(
              Class.forName("net.caffeinemc.mods.sodium.client.config.ConfigManager")
                  .getField("CONFIG")
                  .get(null));
      var options =
          (List<?>)
              Objects.requireNonNull(config.getClass().getMethod("getModOptions").invoke(config));
      for (Object mod : options) {
        if (!"cbbg".equals(mod.getClass().getMethod("configId").invoke(mod))) continue;
        var pages = (List<?>) Objects.requireNonNull(mod.getClass().getMethod("pages").invoke(mod));
        if (pages.size() != 1) throw new AssertionError("Expected one CBBG page in Sodium");
        Object page = pages.getFirst();
        var open =
            (Consumer<Screen>)
                Objects.requireNonNull(
                    page.getClass().getMethod("currentScreenConsumer").invoke(page));
        open.accept(parent);
        return;
      }
      throw new AssertionError("Sodium did not register CBBG settings");
    } catch (ReflectiveOperationException failure) {
      throw new LinkageError("Could not open CBBG settings through Sodium", failure);
    }
  }
}
