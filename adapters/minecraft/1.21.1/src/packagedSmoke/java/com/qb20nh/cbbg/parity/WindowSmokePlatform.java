package com.qb20nh.cbbg.parity;

import com.qb20nh.cbbg.parity.NativeWindowSmoke.StorageFormat;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;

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
    return "OpenGL";
  }

  static String vendor() {
    return Objects.requireNonNull(GL11.glGetString(GL11.GL_VENDOR));
  }

  static @Nullable StorageFormat format(Minecraft client) {
    return NativeWindowSmoke.openGlStorageFormat(client.getMainRenderTarget().getColorTextureId());
  }
}
