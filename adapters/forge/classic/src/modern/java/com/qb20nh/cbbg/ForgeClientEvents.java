package com.qb20nh.cbbg;

import com.qb20nh.cbbg.config.gui.CbbgConfigScreen;
import com.qb20nh.cbbg.render.GenerationNotifications;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.GameShuttingDownEvent;
import net.minecraftforge.fml.ModLoadingContext;
import org.jspecify.annotations.NullMarked;

@NullMarked
final class ForgeClientEvents {
  private ForgeClientEvents() {}

  static void register() {
    @SuppressWarnings("removal")
    ModLoadingContext loadingContext = ModLoadingContext.get();
    loadingContext.registerExtensionPoint(
        ConfigScreenHandler.ConfigScreenFactory.class,
        () ->
            new ConfigScreenHandler.ConfigScreenFactory(
                (client, parent) -> new CbbgConfigScreen(parent)));
    MinecraftForge.EVENT_BUS.addListener(
        (ClientPlayerNetworkEvent.LoggingIn event) -> GenerationNotifications.onWorldJoin());
    MinecraftForge.EVENT_BUS.addListener((GameShuttingDownEvent event) -> CbbgClient.close());
  }
}
