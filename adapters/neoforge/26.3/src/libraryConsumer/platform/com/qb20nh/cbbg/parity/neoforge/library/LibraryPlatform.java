package com.qb20nh.cbbg.parity.neoforge.library;

import com.mojang.blaze3d.systems.RenderSystem;
import java.io.IOException;
import java.io.InputStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.NullMarked;

@NullMarked
final class LibraryPlatform {
  private LibraryPlatform() {}

  static boolean ready(Minecraft client) {
    return client.gui.screen() instanceof TitleScreen && client.gui.overlay() == null;
  }

  static String backend() {
    return RenderSystem.getDevice().getDeviceInfo().backendName();
  }

  static InputStream shader(Minecraft client) throws IOException {
    var shader = Identifier.fromNamespaceAndPath("cbbg", "shaders/include/dither.glsl");
    return client.getResourceManager().getResourceOrThrow(shader).open();
  }
}
