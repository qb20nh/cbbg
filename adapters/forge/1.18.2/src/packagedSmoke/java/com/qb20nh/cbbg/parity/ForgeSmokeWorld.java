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
import org.jspecify.annotations.NullMarked;

@NullMarked
final class ForgeSmokeWorld {
  private ForgeSmokeWorld() {}

  static void create(Minecraft client, String world, boolean flat) {
    var rules = new GameRules();
    if (ForgeGameplayCapture.requested()) rules.getRule(GameRules.RULE_SPAWN_RADIUS).set(0, null);
    var access = RegistryAccess.builtinCopy().freeze();
    var dimensions = DimensionType.defaultDimensions(access, 1234L);
    if (flat) {
      var structures = access.registryOrThrow(Registry.STRUCTURE_SET_REGISTRY);
      var settings =
          FlatLevelGeneratorSettings.getDefault(
              access.registryOrThrow(Registry.BIOME_REGISTRY), structures);
      dimensions =
          WorldGenSettings.withOverworld(
              access.registryOrThrow(Registry.DIMENSION_TYPE_REGISTRY),
              dimensions,
              new FlatLevelSource(structures, settings));
    }
    client.createLevel(
        world,
        new LevelSettings(
            "CBBG Forge smoke",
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
