package com.qb20nh.cbbg;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.qb20nh.cbbg.command.CbbgClientCommands;
import com.qb20nh.cbbg.compat.iris.IrisCompat;
import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.config.gui.CbbgConfigScreen;
import com.qb20nh.cbbg.render.ClassicDither;
import com.qb20nh.cbbg.render.ClassicFramebuffers;
import com.qb20nh.cbbg.render.ClassicNoise;
import com.qb20nh.cbbg.render.GenerationNotifications;
import java.io.IOException;
import java.util.Objects;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterShadersEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.GameShuttingDownEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.jspecify.annotations.NullMarked;

@NullMarked
public final class CbbgClient {
  static {
    // Minecraft may allocate its first target before Forge constructs the mod entrypoint.
    CbbgForge.initializeConfig();
  }

  private CbbgClient() {}

  public static CbbgConfig.Mode getEffectiveMode() {
    return IrisCompat.isShaderPackActive() ? CbbgConfig.Mode.DISABLED : CbbgConfig.get().mode();
  }

  public static boolean isEnabled() {
    return getEffectiveMode().isActive();
  }

  public static void initialize() {
    CbbgClientCommands.register(ClassicFramebuffers::tick, ClassicNoise::reload);
    // Retain the loading context API shared by Forge and early NeoForge 1.20.1.
    @SuppressWarnings("removal")
    var modBus = FMLJavaModLoadingContext.get().getModEventBus();
    modBus.addListener(CbbgClient::registerShaders);
    @SuppressWarnings("removal")
    ModLoadingContext loadingContext = ModLoadingContext.get();
    loadingContext.registerExtensionPoint(
        ConfigScreenHandler.ConfigScreenFactory.class,
        () ->
            new ConfigScreenHandler.ConfigScreenFactory(
                (client, parent) -> new CbbgConfigScreen(parent)));
    MinecraftForge.EVENT_BUS.addListener(
        (TickEvent.ClientTickEvent event) -> {
          if (event.phase != TickEvent.Phase.END) return;
          ClassicFramebuffers.tick();
          ClassicDither.tick();
          GenerationNotifications.tick();
        });
    MinecraftForge.EVENT_BUS.addListener(
        (ClientPlayerNetworkEvent.LoggingIn event) -> GenerationNotifications.onWorldJoin());
    MinecraftForge.EVENT_BUS.addListener(
        (GameShuttingDownEvent event) -> {
          ClassicNoise.close();
          ClassicDither.close();
        });
  }

  private static void registerShaders(RegisterShadersEvent event) {
    try {
      event.registerShader(
          new ShaderInstance(
              ShaderResources.provider(event),
              Objects.requireNonNull(ResourceLocation.tryParse("cbbg:classic_dither")),
              DefaultVertexFormat.POSITION_TEX_COLOR),
          ClassicDither::setShader);
    } catch (IOException failure) {
      ClassicDither.onShaderLoadFailure(failure);
    }
  }
}
