package com.qb20nh.cbbg.parity;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.command.ICommandSender;
import net.minecraft.util.ScreenShotHelper;
import net.minecraftforge.client.ClientCommandHandler;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

final class ForgeGl2Smoke {
  private static final String[] MODES = {"enabled", "demo", "disabled", "enabled"};
  private int step;
  private int frames;

  void tick(Minecraft client, ICommandSender player) throws IOException {
    if (step == MODES.length || ++frames % 30 != 0) return;
    Framebuffer target = client.getFramebuffer();
    int format = textureFormat(target);
    if (format != (step == 2 ? GL11.GL_RGBA8 : GL30.GL_RGBA16F))
      throw new IllegalStateException("Unexpected framebuffer format " + format + " at " + step);
    String capture = (step == 3 ? "restored" : MODES[step]) + ".png";
    if (!checkPixels(target, capture)) {
      if (frames >= 1800) throw new IllegalStateException("Noise did not become ready");
      return;
    }
    System.out.println(
        "CBBG_FORGE_FORMAT_PASS "
            + capture
            + " format="
            + format
            + " renderer="
            + GL11.glGetString(GL11.GL_RENDERER));
    frames = 0;
    if (++step == MODES.length) {
      System.out.println("CBBG GL2 PASS");
      client.shutdown();
    } else if (ClientCommandHandler.instance.executeCommand(player, "/cbbg mode set " + MODES[step])
        != 1) {
      throw new IllegalStateException("CBBG did not handle the mode command");
    }
  }

  private static int textureFormat(Framebuffer target) {
    int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
    try {
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, target.framebufferTexture);
      return GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT);
    } finally {
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous);
    }
  }

  private boolean checkPixels(Framebuffer target, String capture) throws IOException {
    int previous = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
    GL11.glPushAttrib(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_SCISSOR_BIT);
    try {
      GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, target.framebufferObject);
      GL11.glDisable(GL11.GL_SCISSOR_TEST);
      GL11.glColorMask(true, true, true, true);
      GL11.glClearColor(0.25f, 0.25f, 0.25f, 1f);
      GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
    } finally {
      GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, previous);
      GL11.glPopAttrib();
    }
    ScreenShotHelper.saveScreenshot(
        new File("."), capture, target.framebufferWidth, target.framebufferHeight, target);
    File file = new File("screenshots", capture);
    BufferedImage image = ImageIO.read(file);
    try {
      int mid = image.getWidth() / 2;
      int y = image.getHeight() / 2;
      int divider = image.getRGB(mid, y) & 255;
      int left = image.getRGB(2, y) & 255;
      boolean leftVaried = false;
      int first = image.getRGB(mid + 2, y) & 255;
      boolean varied = false;
      for (int x = 2; x < mid - 2; x++) {
        int before = image.getRGB(x, y) & 255;
        leftVaried |= before != left;
        if ((step == 1 || step == 2) && before != 64)
          throw new IllegalStateException("Unexpected noise on undithered half");
        int red = image.getRGB(mid + x, y) & 255;
        if (red < 62 || red > 65) throw new IllegalStateException("Invalid dithered pixel");
        varied |= red != first;
      }
      if ((step == 0 || step == 3) && !(leftVaried && varied)) return false;
      if (step == 2) {
        if (varied || first != 64) throw new IllegalStateException("Noise while disabled");
      } else if (step == 1) {
        System.out.println("CBBG GL2 demo divider=" + divider + " varied=" + varied);
        if (!varied || divider < 189 || divider > 193)
          throw new IllegalStateException("Missing demo noise or divider");
      }
      java.nio.file.Files.move(file.toPath(), new File(capture).toPath());
      return true;
    } finally {
      image.flush();
    }
  }
}
