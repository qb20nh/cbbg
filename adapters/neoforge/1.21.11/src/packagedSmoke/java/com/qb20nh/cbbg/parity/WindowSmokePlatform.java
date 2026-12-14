package com.qb20nh.cbbg.parity;

import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.systems.RenderSystem;
import com.qb20nh.cbbg.parity.NativeWindowSmoke.StorageFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.neoforged.neoforge.client.blaze3d.validation.ValidationGpuTexture;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@NullMarked
final class WindowSmokePlatform {
  private WindowSmokePlatform() {}

  static @Nullable Screen screen(Minecraft client) {
    return client.screen;
  }

  static void setScreen(Minecraft client, Screen screen) {
    client.setScreen(screen);
  }

  static boolean hasOverlay(Minecraft client) {
    return client.getOverlay() != null;
  }

  static String backend() {
    return RenderSystem.getDevice().getBackendName();
  }

  static String vendor() {
    return RenderSystem.getDevice().getVendor();
  }

  static @Nullable StorageFormat format(Minecraft client) {
    var color = client.getMainRenderTarget().getColorTexture();
    if (color instanceof ValidationGpuTexture wrapped) color = wrapped.getRealTexture();
    return color instanceof GlTexture texture
        ? NativeWindowSmoke.openGlStorageFormat(texture.glId())
        : null;
  }
}
