package com.qb20nh.cbbg.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.qb20nh.cbbg.render.FabricDither;
import net.minecraft.client.Screenshot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(Screenshot.class)
abstract class ScreenshotMixin {
  @Redirect(
      method = "takeScreenshot",
      at =
          @At(
              value = "INVOKE",
              target = "Lcom/mojang/blaze3d/platform/NativeImage;downloadTexture(IZ)V"))
  private static void cbbg$read(
      NativeImage image, int level, boolean opaque, int width, int height, RenderTarget source) {
    FabricDither.screenshot(source, () -> image.downloadTexture(level, opaque));
  }
}
