package com.qb20nh.cbbg;

import com.qb20nh.cbbg.command.CbbgClientCommands;
import com.qb20nh.cbbg.compat.iris.IrisCompat;
import com.qb20nh.cbbg.compat.sulkan.ShaderCompat;
import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.config.gui.CbbgConfigScreen;
import com.qb20nh.cbbg.render.DitherController;
import com.qb20nh.cbbg.render.GenerationNotifications;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;
import org.jspecify.annotations.NullMarked;
import org.slf4j.LoggerFactory;

@Mod(value = Cbbg.MOD_ID, dist = Dist.CLIENT)
@NullMarked
public final class CbbgClient {
  public CbbgClient(IEventBus modBus, ModContainer container) {
    CbbgConfig.configure(
        FMLPaths.CONFIGDIR.get().resolve("cbbg.json"), LoggerFactory.getLogger(Cbbg.MOD_ID)::warn);
    CbbgConfig.get();
    CbbgClientCommands.register(DitherController::resetAfterToggle, DitherController::reloadStbn);
    NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> GenerationNotifications.tick());
    NeoForge.EVENT_BUS.addListener(
        (ClientPlayerNetworkEvent.LoggingIn event) -> GenerationNotifications.onWorldJoin());
    ClientEvents.register(modBus);
    container.registerExtensionPoint(
        IConfigScreenFactory.class, (ignored, parent) -> new CbbgConfigScreen(parent));
  }

  public static CbbgConfig.Mode getEffectiveMode() {
    return areShadersActive() ? CbbgConfig.Mode.DISABLED : CbbgConfig.get().mode();
  }

  public static boolean areShadersActive() {
    return IrisCompat.isShaderPackActive() || ShaderCompat.isSulkanActive();
  }

  public static boolean isEnabled() {
    return getEffectiveMode().isActive();
  }
}
