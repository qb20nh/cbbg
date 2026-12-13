package com.qb20nh.cbbg.parity;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import org.jspecify.annotations.NullMarked;

@NullMarked
final class ClassicSettingsControls {
  private ClassicSettingsControls() {}

  static boolean titleIs(Screen screen, String key) {
    return screen.getTitle().getString().equals(I18n.get(key));
  }

  static void click(Screen screen, String translation) {
    String label = I18n.get(translation);
    var widget =
        screen.children().stream()
            .filter(AbstractWidget.class::isInstance)
            .map(candidate -> (AbstractWidget) candidate)
            .filter(candidate -> candidate.getMessage().getString().equals(label))
            .findFirst()
            .orElseThrow(() -> new AssertionError("No control with label " + label));
    if (!ClassicSmokePlatform.click(screen, widget)) {
      throw new AssertionError("Control did not accept mouse input: " + label);
    }
  }
}
