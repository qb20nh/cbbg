package com.qb20nh.cbbg.parity;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import org.jspecify.annotations.NullMarked;

@NullMarked
final class ClassicSmokePlatform {
  private ClassicSmokePlatform() {}

  static String language(Minecraft client) {
    return client.getLanguageManager().getSelected().getCode();
  }

  static void selectLanguage(Minecraft client, String code) {
    var manager = client.getLanguageManager();
    manager.setSelected(java.util.Objects.requireNonNull(manager.getLanguage(code)));
  }

  static boolean click(Screen screen, AbstractWidget widget) {
    return screen.mouseClicked(
        widget.x + widget.getWidth() / 2.0, widget.y + widget.getHeight() / 2.0, 0);
  }
}
