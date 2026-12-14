package com.qb20nh.cbbg.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.qb20nh.cbbg.render.ForgeFramebuffers;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.client.shader.ShaderGroup;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ShaderGroup.class)
public abstract class ShaderGroupMixin {
  @WrapOperation(
      method = "addFramebuffer",
      at = @At(value = "NEW", target = "(IIZ)Lnet/minecraft/client/shader/Framebuffer;"))
  // skipcq: JAVA-W0324
  private Framebuffer cbbg$target(
      int width, int height, boolean depth, Operation<Framebuffer> original) {
    return ForgeFramebuffers.track(original.call(width, height, depth));
  }
}
