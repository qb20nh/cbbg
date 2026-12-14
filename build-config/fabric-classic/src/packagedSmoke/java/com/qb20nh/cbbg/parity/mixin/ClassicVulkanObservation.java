package com.qb20nh.cbbg.parity.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.qb20nh.cbbg.parity.ClassicVulkanSmoke;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "net.vulkanmod.vulkan.Renderer", remap = false)
abstract class ClassicVulkanObservation {
  @WrapOperation(
      method = "beginRenderPass",
      at =
          @At(
              value = "INVOKE",
              target =
                  "Lnet/vulkanmod/vulkan/pass/MainPass;begin(Lorg/lwjgl/vulkan/VkCommandBuffer;Lorg/lwjgl/system/MemoryStack;)V"))
  // Mixin invokes this wrapper at MainPass.begin in VulkanMod.
  // skipcq: JAVA-W0324
  private void cbbg$observeAllocation(
      @Coerce Object pass,
      @Coerce Object commands,
      @Coerce Object stack,
      Operation<Void> original) {
    try {
      original.call(pass, commands, stack);
    } catch (RuntimeException failure) {
      ClassicVulkanSmoke.checkAllocationFailure(failure);
      // Only the fixture retries, after the failed pass released its partial scene.
      original.call(pass, commands, stack);
    }
  }

  @Inject(
      method = "endFrame",
      at =
          @At(
              value = "INVOKE",
              target =
                  "Lnet/vulkanmod/vulkan/pass/MainPass;end(Lorg/lwjgl/vulkan/VkCommandBuffer;)V"))
  private void cbbg$drawPixelFixture(CallbackInfo ci) {
    ClassicVulkanSmoke.drawPixelFixture();
  }

  @ModifyExpressionValue(
      method = "submitFrame",
      at =
          @At(
              value = "INVOKE",
              target =
                  "Lorg/lwjgl/vulkan/KHRSwapchain;vkQueuePresentKHR(Lorg/lwjgl/vulkan/VkQueue;Lorg/lwjgl/vulkan/VkPresentInfoKHR;)I"))
  // Mixin calls this handler after VulkanMod presents the frame.
  // skipcq: JAVA-W0324
  private int cbbg$observePresent(int result) {
    if (result == 0) ClassicVulkanSmoke.observePresent(); // VK_SUCCESS
    return result;
  }

  @Inject(method = "uploadAndBindUBOs", at = @At("HEAD"))
  private void cbbg$observeDither(@Coerce Object pipeline, CallbackInfo ci) {
    ClassicVulkanSmoke.observeDither(pipeline);
  }
}
