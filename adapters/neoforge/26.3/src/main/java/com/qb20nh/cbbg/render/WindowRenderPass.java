package com.qb20nh.cbbg.render;

import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPass;
import com.qb20nh.cbbg.mixin.VulkanCommandEncoderAccessor;
import org.jspecify.annotations.NullMarked;
import org.lwjgl.vulkan.VkCommandBuffer;

@NullMarked
final class WindowRenderPass {
  private WindowRenderPass() {}

  static VulkanRenderPass create(
      VulkanDevice device,
      VulkanCommandEncoder encoder,
      VkCommandBuffer command,
      int width,
      int height) {
    return new VulkanRenderPass(
        device,
        encoder,
        command,
        ((VulkanCommandEncoderAccessor) encoder).cbbg$checkpoints(),
        new RenderPass.RenderArea(0, 0, width, height),
        width,
        height,
        false,
        false, // This window pass has no stencil attachment.
        () -> "CBBG window dither");
  }
}
