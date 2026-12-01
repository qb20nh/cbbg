package com.qb20nh.cbbg;

import com.qb20nh.cbbg.command.CbbgClientCommands;
import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.config.gui.CbbgConfigScreen;
import com.qb20nh.cbbg.debug.CbbgDebugEntry;
import com.qb20nh.cbbg.render.CbbgDither;
import com.qb20nh.cbbg.render.GenerationNotifications;
import net.minecraft.client.gui.components.debug.DebugScreenEntryStatus;
import net.minecraft.client.gui.components.debug.DebugScreenProfile;
import net.minecraft.resources.Identifier;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterDebugEntriesEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;
import org.jspecify.annotations.NullMarked;

@Mod(value = Cbbg.MOD_ID, dist = Dist.CLIENT)
@NullMarked
public final class CbbgNeoForgeClient {
  public CbbgNeoForgeClient(IEventBus modBus, ModContainer container) {
    CbbgConfig.configure(
        FMLPaths.CONFIGDIR.get().resolve(Cbbg.MOD_ID + ".json"), Cbbg.LOGGER::warn);
    CbbgConfig.get();
    CbbgClientCommands.register(CbbgDither::resetAfterToggle, CbbgDither::reloadStbn);
    NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> GenerationNotifications.tick());
    NeoForge.EVENT_BUS.addListener(
        (ClientPlayerNetworkEvent.LoggingIn event) -> GenerationNotifications.onWorldJoin());
    modBus.addListener(CbbgNeoForgeClient::registerHud);
    modBus.addListener(CbbgNeoForgeClient::registerDebugEntry);
    container.registerExtensionPoint(
        IConfigScreenFactory.class, (ignored, parent) -> new CbbgConfigScreen(parent));
  }

  private static void registerDebugEntry(RegisterDebugEntriesEvent event) {
    var id = Identifier.fromNamespaceAndPath(Cbbg.MOD_ID, "cbbg");
    event.register(id, new CbbgDebugEntry());
    event.includeInProfile(id, DebugScreenProfile.DEFAULT, DebugScreenEntryStatus.IN_OVERLAY);
    event.includeInProfile(id, DebugScreenProfile.PERFORMANCE, DebugScreenEntryStatus.IN_OVERLAY);
  }

  private static void registerHud(RegisterGuiLayersEvent event) {
    event.registerAboveAll(
        Identifier.fromNamespaceAndPath(Cbbg.MOD_ID, "hud_overlay"),
        (graphics, _) -> {
          if (CbbgClient.isDemoMode()) {
            CbbgClient.renderDemoLabels(graphics);
          }
        });
  }
}
