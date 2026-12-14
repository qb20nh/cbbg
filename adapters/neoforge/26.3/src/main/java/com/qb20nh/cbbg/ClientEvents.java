package com.qb20nh.cbbg;

import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.debug.CbbgDebugEntry;
import com.qb20nh.cbbg.render.NeoForgeHudText;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.debug.DebugScreenEntryStatus;
import net.minecraft.client.gui.components.debug.DebugScreenProfile;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.RegisterDebugEntriesEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import org.jspecify.annotations.NullMarked;

@NullMarked
final class ClientEvents {
  private ClientEvents() {}

  static void register(IEventBus modBus) {
    modBus.addListener(ClientEvents::registerHud);
    modBus.addListener(ClientEvents::registerDebugEntry);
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
        (graphics, deltaTracker) -> {
          if (CbbgClient.getEffectiveMode() != CbbgConfig.Mode.DEMO) {
            return;
          }
          var font = Minecraft.getInstance().font;
          int centerX = graphics.guiWidth() / 2;
          Component left = Component.translatable("cbbg.hud.demo.left");
          Component right = Component.translatable("cbbg.hud.demo.right");
          NeoForgeHudText.draw(graphics, font, left, centerX - 6 - font.width(left));
          NeoForgeHudText.draw(graphics, font, right, centerX + 6);
        });
  }
}
