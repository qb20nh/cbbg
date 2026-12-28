package com.qb20nh.cbbg.gametest.mixin;

import com.mojang.renderpearl.backend.api.BackendRenderPipeline;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPass;
import com.qb20nh.cbbg.gametest.EarlyStartupGameTest;
import java.lang.management.ManagementFactory;
import org.jspecify.annotations.NullMarked;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Direct Vulkan presentation bypasses the frontend. Count each draw once at the backend.
@Mixin(
    value = VulkanRenderPass.class,
    targets = "com.mojang.renderpearl.backend.opengl.GlRenderPass")
@NullMarked
public class EarlyRenderPassMixin {
  @Unique private boolean cbbgTestPass;

  @Inject(method = "setPipeline", at = @At("RETURN"))
  private void cbbgTestPipeline(BackendRenderPipeline pipeline, CallbackInfo ci) {
    cbbgTestPass = EarlyStartupGameTest.ditherPipelines.contains(pipeline);
  }

  @Inject(method = "draw(IIII)V", at = @At("RETURN"))
  private void cbbgTestDraw(
      int count, int instances, int firstVertex, int firstInstance, CallbackInfo ci) {
    if (cbbgTestPass) {
      EarlyStartupGameTest.draws.incrementAndGet();
      EarlyStartupGameTest.firstDrawMillis.compareAndSet(
          0, ManagementFactory.getRuntimeMXBean().getUptime());
    }
  }
}
