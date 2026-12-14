package com.qb20nh.cbbg.parity;

import java.io.IOException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.world.GameType;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;

@Mod(modid = "cbbg_installed_smoke", version = "1", clientSideOnly = true)
public final class InstalledSmoke {
  private final ForgeGl2Smoke smoke = new ForgeGl2Smoke();
  private boolean started;

  @Mod.EventHandler
  public void init(FMLInitializationEvent event) {
    if ("nothirium".equals(System.getProperty("cbbg.test.forge.profile"))) {
      if (!Loader.isModLoaded("nothirium") || !Loader.isModLoaded("renderlib"))
        throw new IllegalStateException("Expected Nothirium and RenderLib");
      System.out.println("CBBG_FORGE_PROFILE_PASS nothirium");
    }
    MinecraftForge.EVENT_BUS.register(this);
  }

  @SubscribeEvent
  public void render(TickEvent.RenderTickEvent event) throws IOException {
    if (event.phase != TickEvent.Phase.END) return;
    Minecraft client = Minecraft.getMinecraft();
    if (!started && client.currentScreen instanceof GuiMainMenu) {
      started = true;
      client.launchIntegratedServer(
          "cbbg-forge-smoke",
          "cbbg-forge-smoke",
          new WorldSettings(1234L, GameType.CREATIVE, false, false, WorldType.FLAT));
    } else if (started
        && client.currentScreen == null
        && client.player != null
        && client.world != null) {
      smoke.tick(client, client.player);
    }
  }
}
