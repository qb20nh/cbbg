package com.qb20nh.cbbg.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.qb20nh.cbbg.render.ForgeFramebuffers;
import com.qb20nh.cbbg.render.Gl2Framebuffers;
import java.nio.IntBuffer;
import net.minecraft.client.shader.Framebuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Framebuffer.class)
public abstract class FramebufferMixin {
  @WrapOperation(
      method = "createFramebuffer",
      at =
          @At(
              value = "INVOKE",
              target =
                  "Lnet/minecraft/client/renderer/GlStateManager;glTexImage2D(IIIIIIIILjava/nio/IntBuffer;)V"))
  // skipcq: JAVA-W0324
  private void cbbg$color(
      int target,
      int level,
      int internal,
      int width,
      int height,
      int border,
      int format,
      int type,
      IntBuffer pixels,
      Operation<Void> original) {
    if (ForgeFramebuffers.owns((Framebuffer) (Object) this)) {
      Gl2Framebuffers.allocateColor(
          ForgeFramebuffers.requestedFormat(),
          internal,
          selected ->
              original.call(target, level, selected, width, height, border, format, type, pixels));
    } else original.call(target, level, internal, width, height, border, format, type, pixels);
  }
}
