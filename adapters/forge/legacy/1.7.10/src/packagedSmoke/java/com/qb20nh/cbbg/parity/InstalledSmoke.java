package com.qb20nh.cbbg.parity;

import cpw.mods.fml.client.FMLClientHandler;
import cpw.mods.fml.client.IModGuiFactory;
import cpw.mods.fml.client.config.GuiConfig;
import cpw.mods.fml.client.config.GuiConfigEntries;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import java.io.IOException;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.client.gui.GuiScreen;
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

  private static void checkSettings(GuiScreen parent) {
    IModGuiFactory factory =
        FMLClientHandler.instance()
            .getGuiFactoryFor(Loader.instance().getIndexedModList().get("cbbg"));
    GuiConfig screen;
    try {
      screen =
          (GuiConfig)
              factory.mainConfigGuiClass().getConstructor(GuiScreen.class).newInstance(parent);
    } catch (ReflectiveOperationException failure) {
      throw new AssertionError("Cannot open Forge settings", failure);
    }
    String names =
        screen.configElements.stream()
            .map(element -> element.getName())
            .collect(Collectors.joining(","));
    if (!names.equals("mode,strength,size,depth,seed,notify_chat,generate")) {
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
        && client.thePlayer != null
        && client.theWorld != null) {
      smoke.tick(client, client.thePlayer);
    }
  }
}
