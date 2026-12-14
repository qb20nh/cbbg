package com.qb20nh.cbbg;

import com.qb20nh.cbbg.command.CbbgClientCommands;
import com.qb20nh.cbbg.compat.iris.IrisCompat;
import com.qb20nh.cbbg.compat.sulkan.ShaderCompat;
import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.config.gui.CbbgConfigScreen;
import com.qb20nh.cbbg.render.DitherController;
import com.qb20nh.cbbg.render.ForgeHudText;
import com.qb20nh.cbbg.render.GenerationNotifications;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.client.event.AddGuiOverlayLayersEvent;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.jspecify.annotations.NullMarked;

@NullMarked
public final class CbbgClient {
  static {
    CbbgForge.initializeConfig();
  }

  private CbbgClient() {}

  public static CbbgConfig.Mode getEffectiveMode() {
    return areShadersActive() ? CbbgConfig.Mode.DISABLED : CbbgConfig.get().mode();
  }

  public static boolean areShadersActive() {
    return IrisCompat.isShaderPackActive() || ShaderCompat.isSulkanActive();
  }

  public static boolean isEnabled() {
    return getEffectiveMode().isActive();
  }

  public static void initialize(FMLJavaModLoadingContext context) {
    CbbgClientCommands.register(DitherController::resetAfterToggle, DitherController::reloadStbn);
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
                      if (getEffectiveMode() != CbbgConfig.Mode.DEMO) return;
                      var font = Minecraft.getInstance().font;
                      int centerX = graphics.guiWidth() / 2;
                      Component left = Component.translatable("cbbg.hud.demo.left");
                      Component right = Component.translatable("cbbg.hud.demo.right");
                      ForgeHudText.draw(graphics, font, left, centerX - 6 - font.width(left));
                      ForgeHudText.draw(graphics, font, right, centerX + 6);
                    }));
  }
}
