package com.qb20nh.cbbg.parity;

import net.minecraft.client.Minecraft;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.DataPackConfig;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

final class FabricSmokePlatform {
  static final boolean CHECK_HUD_BATCHING = true;
  static final boolean SATIN_CUSTOM_FORMATS = false;

  private FabricSmokePlatform() {}

  static void createWorld(Minecraft client, String world) {
    var rules = new GameRules();
    var access = RegistryAccess.builtinCopy().freeze();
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
                rules,
                DataPackConfig.DEFAULT),
            access,
            access
                .registryOrThrow(Registry.WORLD_PRESET_REGISTRY)
                .getHolderOrThrow(WorldPresets.FLAT)
                .value()
                .createWorldGenSettings(1234L, false, false));
  }
}
