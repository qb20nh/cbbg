package com.qb20nh.cbbg.parity.neoforge.library;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.NullMarked;
import org.lwjgl.opengl.GL11;
import org.slf4j.LoggerFactory;

@NullMarked
final class LibraryPlatform {
  private LibraryPlatform() {}

  static boolean ready(Minecraft client) {
    return client.screen instanceof TitleScreen && client.getOverlay() == null;
  }

  static String backend() {
    LoggerFactory.getLogger(LibraryPlatform.class)
        .info(
            "CBBG_LIBRARY_GL driver={}", Objects.requireNonNull(GL11.glGetString(GL11.GL_VERSION)));
    return "OpenGL";
  }

  static InputStream shader(Minecraft client) throws IOException {
    var shader = ResourceLocation.withDefaultNamespace("shaders/include/cbbg_dither.glsl");
    return client.getResourceManager().getResourceOrThrow(shader).open();
  }
}
