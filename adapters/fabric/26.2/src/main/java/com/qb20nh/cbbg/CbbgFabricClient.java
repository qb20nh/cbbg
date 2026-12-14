package com.qb20nh.cbbg;

import com.qb20nh.cbbg.command.CbbgClientCommands;
import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.render.CbbgDither;
import com.qb20nh.cbbg.render.GenerationNotifications;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.NullMarked;

@NullMarked
public final class CbbgFabricClient implements ClientModInitializer {

  @Override
  public void onInitializeClient() {
    CbbgEarlyInit.configureSettings();
    // Ensure config is loaded early.
    CbbgConfig.get();

    // Register HUD element
    HudElementRegistry.addLast(
        Identifier.fromNamespaceAndPath(Cbbg.MOD_ID, "hud_overlay"),
        (context, _) -> {
          if (!CbbgClient.isDemoMode()) {
            return;
          }
          CbbgClient.renderDemoLabels(context);
        });

    CbbgClientCommands.register(CbbgDither::resetAfterToggle, CbbgDither::reloadStbn);

    ClientTickEvents.END_CLIENT_TICK.register(_ -> GenerationNotifications.tick());
    ClientPlayConnectionEvents.JOIN.register(
        (_, _, client) -> GenerationNotifications.onWorldJoin());

    Cbbg.LOGGER.info("cbbg loaded");
  }
}
