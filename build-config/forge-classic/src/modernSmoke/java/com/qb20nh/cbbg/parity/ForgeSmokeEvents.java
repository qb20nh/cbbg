package com.qb20nh.cbbg.parity;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.GameShuttingDownEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.fml.ModList;
import org.jspecify.annotations.NullMarked;

@NullMarked
final class ForgeSmokeEvents {
  private ForgeSmokeEvents() {}

  static void observeShutdown() {
    if (ForgeNoiseLifetime.ACTIVE) {
      MinecraftForge.EVENT_BUS.addListener(
          EventPriority.LOWEST,
          (GameShuttingDownEvent event) -> ForgeNoiseLifetime.afterShutdown());
    }
  }

  static Screen configScreen(Minecraft client, Screen parent) {
    var mod = ModList.get().getModContainerById("cbbg").orElseThrow().getModInfo();
    return ConfigScreenHandler.getScreenFactoryFor(mod).orElseThrow().apply(client, parent);
  }
}
