package com.qb20nh.cbbg.parity;

import net.minecraft.client.Minecraft;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.DataPackConfig;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.levelgen.presets.WorldPreset;
import org.jspecify.annotations.NullMarked;

@NullMarked
final class ForgeSmokeWorld {
  private ForgeSmokeWorld() {}

  static void create(Minecraft client, String world, ResourceKey<WorldPreset> preset) {
    var rules = new GameRules();
    if (ForgeGameplayCapture.requested()) rules.getRule(GameRules.RULE_SPAWN_RADIUS).set(0, null);
    var access = RegistryAccess.builtinCopy().freeze();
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
                DataPackConfig.DEFAULT),
            access,
            access
                .registryOrThrow(Registry.WORLD_PRESET_REGISTRY)
                .getHolderOrThrow(preset)
                .value()
                .createWorldGenSettings(1234L, false, false));
  }
}
