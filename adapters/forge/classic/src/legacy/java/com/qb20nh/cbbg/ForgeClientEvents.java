package com.qb20nh.cbbg;

import com.qb20nh.cbbg.config.gui.CbbgConfigScreen;
import com.qb20nh.cbbg.render.GenerationNotifications;
import net.minecraftforge.client.ConfigGuiHandler;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.ModLoadingContext;
import org.jspecify.annotations.NullMarked;

@NullMarked
final class ForgeClientEvents {
  private ForgeClientEvents() {}

  static void register() {
    ModLoadingContext loadingContext = ModLoadingContext.get();
    loadingContext.registerExtensionPoint(
        ConfigGuiHandler.ConfigGuiFactory.class,
        () ->
            new ConfigGuiHandler.ConfigGuiFactory(
                (client, parent) -> new CbbgConfigScreen(parent)));
    MinecraftForge.EVENT_BUS.addListener(
        (ClientPlayerNetworkEvent.LoggedInEvent event) -> GenerationNotifications.onWorldJoin());
  }
}
