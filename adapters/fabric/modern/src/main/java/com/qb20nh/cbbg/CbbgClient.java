package com.qb20nh.cbbg;

import com.qb20nh.cbbg.command.CbbgClientCommands;
import com.qb20nh.cbbg.compat.iris.IrisCompat;
import com.qb20nh.cbbg.compat.sulkan.ShaderCompat;
import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.render.DitherController;
import com.qb20nh.cbbg.render.GenerationNotifications;
import com.qb20nh.cbbg.render.HudPlatform;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.NullMarked;

@NullMarked
public final class CbbgClient implements ClientModInitializer {
  public static CbbgConfig.Mode getEffectiveMode() {
    return areShadersActive() ? CbbgConfig.Mode.DISABLED : CbbgConfig.get().mode();
  }

  public static boolean areShadersActive() {
    return IrisCompat.isShaderPackActive() || ShaderCompat.isSulkanActive();
  }

  public static boolean isEnabled() {
    return getEffectiveMode().isActive();
  }

  @Override
  public void onInitializeClient() {
    CbbgConfig.get();
    CbbgClientCommands.register(DitherController::resetAfterToggle, DitherController::reloadStbn);
    ClientTickEvents.END_CLIENT_TICK.register(client -> GenerationNotifications.tick());
    ClientPlayConnectionEvents.JOIN.register(
        (handler, sender, client) -> GenerationNotifications.onWorldJoin());
    HudPlatform.register(
        Identifier.fromNamespaceAndPath(Cbbg.MOD_ID, "hud_overlay"),
        graphics -> {
          if (getEffectiveMode() != CbbgConfig.Mode.DEMO) {
            return;
          }
          var font = Minecraft.getInstance().font;
          int centerX = graphics.guiWidth() / 2;
          int y = GenerationNotifications.demoLabelY();
          Component left = Component.translatable("cbbg.hud.demo.left");
          Component right = Component.translatable("cbbg.hud.demo.right");
          HudPlatform.text(
              graphics, font, left, centerX - 6 - font.width(left), y, 0xFFFFFFFF, true);
          HudPlatform.text(graphics, font, right, centerX + 6, y, 0xFFFFFFFF, true);
        });
  }
}
