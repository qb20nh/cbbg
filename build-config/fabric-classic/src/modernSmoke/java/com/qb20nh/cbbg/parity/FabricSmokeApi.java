package com.qb20nh.cbbg.parity;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

final class FabricSmokeApi {
  private FabricSmokeApi() {}

  static void createWorld(Minecraft client, String world) {
    client
        .createWorldOpenFlows()
        .createFreshLevel(
            world,
            new LevelSettings(
                "CBBG smoke",
                GameType.CREATIVE,
                false,
                Difficulty.PEACEFUL,
                true,
                new GameRules(),
                WorldDataConfiguration.DEFAULT),
            new WorldOptions(1234L, false, false),
            access ->
                access
                    .registryOrThrow(Registries.WORLD_PRESET)
                    .getHolderOrThrow(WorldPresets.FLAT)
                    .value()
                    .createWorldDimensions());
  }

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
