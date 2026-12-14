package com.qb20nh.cbbg.parity;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import java.io.IOException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldSettings.GameType;
import net.minecraft.world.WorldType;

@Mod(modid = "cbbg_installed_smoke", version = "1")
public final class InstalledSmoke {
  private final ForgeGl2Smoke smoke = new ForgeGl2Smoke();
  private boolean started;

  @Mod.EventHandler
  public void init(FMLInitializationEvent event) {
    boolean angelica = "angelica".equals(System.getProperty("cbbg.test.forge.profile"));
    if (Loader.isModLoaded("angelica") != angelica || Loader.isModLoaded("gtnhlib") != angelica)
      throw new IllegalStateException("Unexpected Angelica or GTNHLib state");
    FMLCommonHandler.instance().bus().register(this);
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
        && client.thePlayer != null
        && client.theWorld != null) {
      smoke.tick(client, client.thePlayer);
    }
  }
}
