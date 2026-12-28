package com.qb20nh.cbbg;

import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraftforge.client.event.RegisterShadersEvent;
import org.jspecify.annotations.NullMarked;

@NullMarked
final class ShaderResources {
  private ShaderResources() {}

  static ResourceProvider provider(RegisterShadersEvent event) {
    return event.getResourceProvider();
  }
}
