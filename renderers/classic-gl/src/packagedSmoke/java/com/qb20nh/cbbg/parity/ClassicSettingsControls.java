package com.qb20nh.cbbg.parity;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.NullMarked;

@NullMarked
final class ClassicSettingsControls {
  private ClassicSettingsControls() {}

  static boolean titleIs(Screen screen, String key) {
    return screen.getTitle().getString().equals(Component.translatable(key).getString());
  }

  static void click(Screen screen, String translation) {
    String label = Component.translatable(translation).getString();
    var widget =
        screen.children().stream()
            .filter(AbstractWidget.class::isInstance)
            .map(candidate -> (AbstractWidget) candidate)
            .filter(candidate -> candidate.getMessage().getString().equals(label))
            .findFirst()
            .orElseThrow(() -> new AssertionError("No control with label " + label));
    if (!screen.mouseClicked(
        widget.getX() + widget.getWidth() / 2.0, widget.getY() + widget.getHeight() / 2.0, 0)) {
      throw new AssertionError("Control did not accept mouse input: " + label);
    }
  }
}
