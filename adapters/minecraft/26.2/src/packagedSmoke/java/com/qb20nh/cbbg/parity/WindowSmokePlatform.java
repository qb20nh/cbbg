package com.qb20nh.cbbg.parity;

import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.systems.RenderSystem;
import com.qb20nh.cbbg.parity.NativeWindowSmoke.StorageFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@NullMarked
final class WindowSmokePlatform {
  private WindowSmokePlatform() {}

  static @Nullable Screen screen(Minecraft client) {
    return client.gui.screen();
  }

  static void setScreen(Minecraft client, Screen screen) {
    client.gui.setScreen(screen);
  }

  static boolean hasOverlay(Minecraft client) {
    return client.gui.overlay() != null;
  }

  static String backend() {
    return RenderSystem.getDevice().getDeviceInfo().backendName();
  }

  static String vendor() {
    return RenderSystem.getDevice().getDeviceInfo().vendorName();
  }

  static @Nullable StorageFormat format(Minecraft client) {
    var texture = client.gameRenderer.mainRenderTarget().getColorTexture();
    if (texture instanceof GlTexture glTexture) {
      return NativeWindowSmoke.openGlStorageFormat(glTexture.glId());
    }
    if (texture == null) {
      return null;
    }
    return switch (texture.getFormat()) {
      case RGBA16_FLOAT -> StorageFormat.RGBA16_FLOAT;
      case RGBA8_UNORM -> StorageFormat.RGBA8_UNORM;
      default -> null;
    };
  }
}
