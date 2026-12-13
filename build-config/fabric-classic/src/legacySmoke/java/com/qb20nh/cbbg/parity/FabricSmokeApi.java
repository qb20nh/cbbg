package com.qb20nh.cbbg.parity;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.fabricmc.fabric.api.client.command.v1.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v1.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.network.chat.TranslatableComponent;

final class FabricSmokeApi {
  private FabricSmokeApi() {}

  static void command(Minecraft client, String command) throws CommandSyntaxException {
    var commands = ClientCommandManager.DISPATCHER;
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
    return text instanceof TranslatableComponent translated && key.equals(translated.getKey());
  }

  static Component literal(String text) {
    return new TextComponent(text);
  }

  static void send(ChatScreen screen, String command) {
    screen.sendMessage(command, true);
  }
}
