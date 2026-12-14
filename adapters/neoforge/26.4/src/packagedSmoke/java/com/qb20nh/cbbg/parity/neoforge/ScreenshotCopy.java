package com.qb20nh.cbbg.parity.neoforge;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.textures.GpuTexture;
import org.jspecify.annotations.NullMarked;

@NullMarked
final class ScreenshotCopy {
  private ScreenshotCopy() {}

  static void copy(GpuTexture source, GpuBuffer buffer, Runnable ready) {
    RenderSystem.getDevice().createCommandEncoder().copyTextureToBuffer(source, buffer, 0, 0);
    RenderSystem.queueFencedTask(ready);
  }
}
