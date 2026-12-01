package com.qb20nh.cbbg.smoke;

import com.qb20nh.cbbg.config.gui.CbbgConfigScreen;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.GameMenuScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.TranslatableText;

final class LegacyMenuParity {
  static int run() {
    if (Boolean.getBoolean("cbbg.test.modMenu")
        || FabricLoader.getInstance().isModLoaded("modmenu")) {
      throw new AssertionError("Wrong Mod Menu fixture for standalone 1.7.10");
    }
    MinecraftClient client = MinecraftClient.getInstance();
    Screen original = client.currentScreen;
    PauseMenu menu = new PauseMenu();
    try {
      client.setScreen(menu);
      menu.init(client, 320, 240);
      menu.clickCbbg();
      if (!(client.currentScreen instanceof CbbgConfigScreen)) {
        throw new AssertionError("The pause menu did not open CBBG settings");
      }
    } finally {
      client.setScreen(original);
    }
    return 3;
  }

  private static final class PauseMenu extends GameMenuScreen {
    void clickCbbg() {
      String label = new TranslatableText("cbbg.config.title").asFormattedString();
      for (Object entry : buttons) {
        ButtonWidget button = (ButtonWidget) entry;
        if (label.equals(button.message)) {
          mouseClicked(button.x + button.getWidth() / 2, button.y + 10, 0);
          return;
        }
      }
      throw new AssertionError("Missing CBBG settings button in the pause menu");
    }
  }
}
