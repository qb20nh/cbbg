package com.qb20nh.cbbg;

import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.config.gui.CbbgConfigScreen;
import com.qb20nh.cbbg.render.ForgeDither;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.IReloadableResourceManager;
import net.minecraft.resources.IResourceManagerReloadListener;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.ExtensionPoint;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.fml.network.FMLNetworkConstants;
import org.apache.commons.lang3.tuple.Pair;

@org.jspecify.annotations.NullMarked
@Mod("cbbg")
public final class CbbgForge {
  public CbbgForge() {
    ModLoadingContext.get()
        .registerExtensionPoint(
            ExtensionPoint.DISPLAYTEST,
            () -> Pair.of(() -> FMLNetworkConstants.IGNORESERVERONLY, (remote, server) -> true));
    if (FMLEnvironment.dist == Dist.CLIENT) {
      CbbgConfig.configure(
          FMLPaths.CONFIGDIR.get().resolve("cbbg.json"),
          (message, failure) -> Logger.getLogger("cbbg").log(Level.WARNING, message, failure));
      CbbgConfig.get();
      Client.register();
    }
  }

  private static final class Client {
    static void register() {
      ModLoadingContext.get()
          .registerExtensionPoint(
              ExtensionPoint.CONFIGGUIFACTORY,
              () -> (client, parent) -> new CbbgConfigScreen(parent));
      FMLJavaModLoadingContext.get().getModEventBus().addListener(Client::setup);
    }

    private static void setup(FMLClientSetupEvent event) {
      event.enqueueWork(
          () -> {
            IReloadableResourceManager resources =
                (IReloadableResourceManager) Minecraft.getInstance().getResourceManager();
            resources.registerReloadListener(
                (IResourceManagerReloadListener)
                    ignored -> ForgeDither.renderer().resourcesReloaded());
          });
    }
  }
}
