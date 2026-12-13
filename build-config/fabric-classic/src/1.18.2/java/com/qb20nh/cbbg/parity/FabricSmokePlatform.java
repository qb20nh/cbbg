package com.qb20nh.cbbg.parity;

import net.minecraft.client.Minecraft;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.DataPackConfig;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.WorldGenSettings;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;

final class FabricSmokePlatform {
  static final boolean CHECK_HUD_BATCHING = false;
  static final boolean SATIN_CUSTOM_FORMATS = false;

  private FabricSmokePlatform() {}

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
}
