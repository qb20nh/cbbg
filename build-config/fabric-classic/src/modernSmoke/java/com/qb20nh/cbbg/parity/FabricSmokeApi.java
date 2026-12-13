package com.qb20nh.cbbg.parity;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

final class FabricSmokeApi {
  private FabricSmokeApi() {}

  static void command(Minecraft client, String command) throws CommandSyntaxException {
    var commands = ClientCommandManager.getActiveDispatcher();
    var connection = client.getConnection();
    if (commands == null
        || connection == null
        || commands.execute(
                command, (FabricClientCommandSource) connection.getSuggestionsProvider())
            != 1) {
      throw new AssertionError("CBBG client command failed: " + command);
    }
  }

  static boolean translated(Component text, String key) {
    return text.getContents() instanceof TranslatableContents translated
        && key.equals(translated.getKey());
  }

  static Component literal(String text) {
    return Component.literal(text);
  }

  static void send(ChatScreen screen, String command) {
    screen.handleChatInput(command, true);
  }
}
