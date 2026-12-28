package com.qb20nh.cbbg;

import com.qb20nh.cbbg.render.FabricDither;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManager;

public final class CbbgClient implements ClientModInitializer {
  @Override
  public void onInitializeClient() {
    ResourceManagerHelper.get(PackType.CLIENT_RESOURCES)
        .registerReloadListener(
            new SimpleSynchronousResourceReloadListener() {
              @Override
              public ResourceLocation getFabricId() {
                return new ResourceLocation("cbbg", "dither");
              }

              @Override
              public void onResourceManagerReload(ResourceManager manager) {
                FabricDither.renderer().resourcesReloaded();
              }
            });
  }
}
