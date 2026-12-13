package com.qb20nh.cbbg.parity;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraftforge.client.ConfigGuiHandler;
import net.minecraftforge.fml.ModList;
import org.jspecify.annotations.NullMarked;

@NullMarked
final class ForgeSmokeEvents {
  private ForgeSmokeEvents() {}

  static void observeShutdown() {
    // Forge 40 uses ForgeShutdownObservation because it has no shutdown event.
  }

  static Screen configScreen(Minecraft client, Screen parent) {
    var mod = ModList.get().getModContainerById("cbbg").orElseThrow().getModInfo();
    return ConfigGuiHandler.getGuiFactoryFor(mod).orElseThrow().apply(client, parent);
  }
}
