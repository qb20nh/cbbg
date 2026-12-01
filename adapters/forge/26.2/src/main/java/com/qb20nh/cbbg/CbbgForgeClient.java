package com.qb20nh.cbbg;

import com.qb20nh.cbbg.command.CbbgClientCommands;
import com.qb20nh.cbbg.config.gui.CbbgConfigScreen;
import com.qb20nh.cbbg.render.CbbgDither;
import com.qb20nh.cbbg.render.GenerationNotifications;
import net.minecraft.resources.Identifier;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.client.event.AddGuiOverlayLayersEvent;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.jspecify.annotations.NullMarked;

@NullMarked
final class CbbgForgeClient {
  private CbbgForgeClient() {}

  static void initialize(FMLJavaModLoadingContext context) {
    CbbgClientCommands.register(CbbgDither::resetAfterToggle, CbbgDither::reloadStbn);
    context.registerExtensionPoint(
        ConfigScreenHandler.ConfigScreenFactory.class,
        () -> new ConfigScreenHandler.ConfigScreenFactory(CbbgConfigScreen::new));
    TickEvent.ClientTickEvent.Post.BUS.addListener(event -> GenerationNotifications.tick());
    ClientPlayerNetworkEvent.LoggingIn.BUS.addListener(
        event -> GenerationNotifications.onWorldJoin());
    AddGuiOverlayLayersEvent.BUS.addListener(
        event ->
            event
                .getLayeredDraw()
                .add(
                    Identifier.fromNamespaceAndPath(Cbbg.MOD_ID, "hud_overlay"),
                    (graphics, deltaTracker) -> {
                      if (CbbgClient.isDemoMode()) CbbgClient.renderDemoLabels(graphics);
                    }));
  }
}
