package com.qb20nh.cbbg;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.qb20nh.cbbg.render.ClassicDither;
import java.io.IOException;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jspecify.annotations.Nullable;

/** Quilt's 1.18.2 API predates Fabric's shader registration and namespaced shader support. */
final class LegacyShaderReload implements SimpleSynchronousResourceReloadListener {
  private @Nullable ShaderInstance shader;

  static void register() {
    LegacyShaderReload listener = new LegacyShaderReload();
    ResourceManagerHelper.get(PackType.CLIENT_RESOURCES).registerReloadListener(listener);
    ClientLifecycleEvents.CLIENT_STOPPING.register(client -> listener.close());
  }

  @Override
  public ResourceLocation getFabricId() {
    return new ResourceLocation("cbbg", "classic_dither");
  }

  @Override
  public void onResourceManagerReload(ResourceManager resources) {
    close();
    try {
      shader =
          new ShaderInstance(
              resources, "cbbg_classic_dither", DefaultVertexFormat.POSITION_TEX_COLOR);
      ClassicDither.setShader(shader);
    } catch (IOException failure) {
      ClassicDither.onShaderLoadFailure(failure);
    }
  }

  private void close() {
    if (shader != null) shader.close();
    shader = null;
  }
}
