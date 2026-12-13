package com.qb20nh.cbbg.parity;

import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPreset;
import org.jspecify.annotations.NullMarked;

@NullMarked
final class ForgeSmokeWorld {
  private ForgeSmokeWorld() {}

  static void create(Minecraft client, String world, ResourceKey<WorldPreset> preset) {
    var rules = new GameRules();
    if (ForgeGameplayCapture.requested()) rules.getRule(GameRules.RULE_SPAWN_RADIUS).set(0, null);
    client
        .createWorldOpenFlows()
        .createFreshLevel(
            world,
            new LevelSettings(
                "CBBG Forge smoke",
                GameType.CREATIVE,
                false,
                Difficulty.PEACEFUL,
                true,
                rules,
                WorldDataConfiguration.DEFAULT),
            new WorldOptions(1234L, false, false),
            access ->
                access
                    .registryOrThrow(Registries.WORLD_PRESET)
                    .getHolderOrThrow(preset)
                    .value()
                    .createWorldDimensions());
  }
}
