package com.qb20nh.cbbg.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.render.ForgeDither;
import com.qb20nh.cbbg.render.Gl2Screenshot;
import java.nio.IntBuffer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.util.ScreenShotHelper;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ScreenShotHelper.class)
public abstract class ScreenshotMixin {
  @WrapOperation(
      method =
          "saveScreenshot(Ljava/io/File;Ljava/lang/String;IILnet/minecraft/client/shader/Framebuffer;)Lnet/minecraft/util/IChatComponent;",
      at =
          @At(
              value = "INVOKE",
              target = "Lorg/lwjgl/opengl/GL11;glGetTexImage(IIIILjava/nio/IntBuffer;)V",
              remap = false))
  private static void cbbg$read(
      int target,
      int level,
      int format,
      int type,
      IntBuffer pixels,
      Operation<Void> original,
      @Local(argsOnly = true) Framebuffer source) {
    Runnable read = () -> original.call(target, level, format, type, pixels);
    if (source != Minecraft.getMinecraft().getFramebuffer()
        || CbbgConfig.get().mode() == CbbgConfig.Mode.DISABLED
        || !OpenGlHelper.isFramebufferEnabled()) {
      read.run();
      return;
    }
    Gl2Screenshot.read(
        source.framebufferTexture,
        source.framebufferTextureWidth,
        source.framebufferTextureHeight,
        ForgeDither.renderer(),
        OpenGlHelper::setActiveTexture,
        texture -> GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture),
        read);
  }
}
