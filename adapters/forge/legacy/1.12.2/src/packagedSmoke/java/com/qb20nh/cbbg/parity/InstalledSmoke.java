package com.qb20nh.cbbg.parity;

import java.io.IOException;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.world.GameType;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.client.FMLClientHandler;
import net.minecraftforge.fml.client.IModGuiFactory;
import net.minecraftforge.fml.client.config.GuiConfig;
import net.minecraftforge.fml.client.config.GuiConfigEntries;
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

  private static void checkSettings(GuiScreen parent) {
    IModGuiFactory factory =
        FMLClientHandler.instance()
            .getGuiFactoryFor(Loader.instance().getIndexedModList().get("cbbg"));
    if (!factory.hasConfigGui()) throw new AssertionError("Missing Forge settings");
    GuiConfig screen = (GuiConfig) factory.createConfigGui(parent);
    String names =
        screen.configElements.stream()
            .map(element -> element.getName())
            .collect(Collectors.joining(","));
    if (!names.equals("mode,strength,size,depth,seed,notify_chat,notify_toast,generate")) {
      throw new AssertionError("Unexpected Forge settings: " + names);
    }
    GuiConfigEntries.ButtonEntry chat =
        (GuiConfigEntries.ButtonEntry) screen.entryList.listEntries.get(5);
    ForgeGl2Smoke.checkToggle(
        GuiConfigEntries.ButtonEntry.class,
        chat,
        chat::getCurrentValue,
        () -> chat.valueButtonPressed(5),
        chat::undoChanges);
    System.out.println("CBBG_FORGE_SETTINGS_PASS " + names);
  }

  @SubscribeEvent
  public void render(TickEvent.RenderTickEvent event) throws IOException {
    if (event.phase != TickEvent.Phase.END) return;
    Minecraft client = Minecraft.getMinecraft();
    if (!started && client.currentScreen instanceof GuiMainMenu) {
      checkSettings(client.currentScreen);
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
