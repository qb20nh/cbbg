package com.qb20nh.cbbg.parity;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.fabricmc.fabric.api.client.command.v1.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v1.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.DataPackConfig;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.WorldGenSettings;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;

final class FabricSmokeApi {
  private FabricSmokeApi() {}

  static void createWorld(Minecraft client, String world) {
    var rules = new GameRules();
    var access = RegistryAccess.builtinCopy().freeze();
    var dimensions = DimensionType.defaultDimensions(access, 1234L);
    var structures = access.registryOrThrow(Registry.STRUCTURE_SET_REGISTRY);
    var settings =
        FlatLevelGeneratorSettings.getDefault(
            access.registryOrThrow(Registry.BIOME_REGISTRY), structures);
    dimensions =
        WorldGenSettings.withOverworld(
            access.registryOrThrow(Registry.DIMENSION_TYPE_REGISTRY),
            dimensions,
            new FlatLevelSource(structures, settings));
    client.createLevel(
        world,
        new LevelSettings(
            "CBBG smoke",
            GameType.CREATIVE,
            false,
            Difficulty.PEACEFUL,
            true,
            rules,
            DataPackConfig.DEFAULT),
        access,
        new WorldGenSettings(1234L, false, false, dimensions));
  }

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
