package com.qb20nh.cbbg.mixin;

import com.qb20nh.cbbg.render.ForgeDither;
import net.minecraft.client.renderer.texture.NativeImage;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.util.ScreenShotHelper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(ScreenShotHelper.class)
abstract class ScreenshotMixin {
  @Redirect(
      method = "takeScreenshot",
      at =
          @At(
              value = "INVOKE",
              target = "Lnet/minecraft/client/renderer/texture/NativeImage;downloadTexture(IZ)V"))
  private static void cbbg$read(
      NativeImage image, int level, boolean opaque, int width, int height, Framebuffer source) {
    ForgeDither.screenshot(source, () -> image.downloadTexture(level, opaque));
  }
}
