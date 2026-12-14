package com.qb20nh.cbbg.gametest;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.RenderPass;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import org.jspecify.annotations.NullMarked;

@NullMarked
final class ReadbackPass {
  private ReadbackPass() {}

  static RenderPass open(TextureTarget rendered) {
    return RenderSystem.getDevice()
        .createCommandEncoder()
        .createRenderPass(
            () -> "CBBG float pipeline fixture",
            RenderPassLayouts.COLOR_ONLY,
            Objects.requireNonNull(rendered.getColorTextureView()),
            Optional.empty());
  }

  static void bind(RenderPass pass) {
    pass.setPipeline(
        RenderSystem.getCompiledPipeline(RenderPipelines.TRACY_BLIT, pass.activeSubpass()));
  }
}
