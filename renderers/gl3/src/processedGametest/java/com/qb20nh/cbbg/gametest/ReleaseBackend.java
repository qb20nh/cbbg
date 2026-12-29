package com.qb20nh.cbbg.gametest;

import net.fabricmc.fabric.api.client.gametest.v1.ClientGameTestContext;
import org.jspecify.annotations.NullMarked;
import org.lwjgl.opengl.GL11;

@NullMarked
final class ReleaseBackend {
  private ReleaseBackend() {}

  static void checkBackend(ClientGameTestContext context) {
    ReleaseGraphics.check(context);
  }

  static String[] identity() {
    return new String[] {
      "opengl",
      String.valueOf(GL11.glGetString(GL11.GL_RENDERER)),
      String.valueOf(GL11.glGetString(GL11.GL_VERSION))
    };
  }
}
