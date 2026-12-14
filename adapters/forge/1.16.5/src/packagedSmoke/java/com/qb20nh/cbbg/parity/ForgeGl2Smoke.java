package com.qb20nh.cbbg.parity;

import java.io.File;
import java.io.IOException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screen.MainMenuScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.renderer.texture.NativeImage;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.util.ScreenShotHelper;
import net.minecraftforge.client.event.ClientChatEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ExtensionPoint;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import org.jspecify.annotations.NullMarked;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

/** Exercises the installed Java 8 mod through Forge events and Minecraft's screenshot path. */
@NullMarked
@Mod("cbbg_installed_smoke")
public final class ForgeGl2Smoke {
  private static final String[] MODES = {"enabled", "demo", "disabled", "enabled"};
  private int step;
  private int frames;

  public ForgeGl2Smoke() {
    MinecraftForge.EVENT_BUS.register(this);
  }

  @SubscribeEvent
  public void tick(TickEvent.RenderTickEvent event) throws IOException {
    if (event.phase != TickEvent.Phase.END || step == MODES.length) return;
    Minecraft client = Minecraft.getInstance();
    Screen parent = client.screen;
    if (!(parent instanceof MainMenuScreen)
        || client.getOverlay() != null
        || ++frames % 30 != 0) return;
    Framebuffer target = client.getMainRenderTarget();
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
      checkSettings(client, parent);
      System.out.println("CBBG GL2 PASS");
      client.stop();
    } else if (!MinecraftForge.EVENT_BUS.post(
        new ClientChatEvent("/cbbg mode set " + MODES[step]))) {
      throw new IllegalStateException("CBBG did not handle the mode command");
    }
  }

  private static void checkSettings(Minecraft client, Screen parent) {
    Screen settings =
        ModList.get()
            .getModContainerById("cbbg")
            .flatMap(mod -> mod.getCustomExtension(ExtensionPoint.CONFIGGUIFACTORY))
            .orElseThrow(() -> new IllegalStateException("Missing CBBG config factory"))
            .apply(client, parent);
    client.setScreen(settings);
    if (settings == null || !settings.equals(client.screen) || settings.children().size() != 9)
      throw new IllegalStateException("Unexpected CBBG settings controls");
    int doneY = (settings.height - 220) / 2 + 19 + 164 + 10;
    if (!settings.mouseClicked(settings.width / 2.0, doneY, 0) || !parent.equals(client.screen))
      throw new IllegalStateException("Done did not restore the parent screen");
    System.out.println("CBBG GL2 settings returned");
  }

  private static int textureFormat(Framebuffer target) {
    int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
    try {
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, target.getColorTextureId());
      return GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT);
    } finally {
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous);
    }
  }

  private boolean checkPixels(Framebuffer target, String capture) throws IOException {
    int previous = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
    GL11.glPushAttrib(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_SCISSOR_BIT);
    try {
      GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, target.frameBufferId);
      GL11.glDisable(GL11.GL_SCISSOR_TEST);
      GL11.glColorMask(true, true, true, true);
      GL11.glClearColor(0.25f, 0.25f, 0.25f, 1f);
      GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
    } finally {
      GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, previous);
      GL11.glPopAttrib();
    }
    try (NativeImage image = ScreenShotHelper.takeScreenshot(target.width, target.height, target)) {
      int mid = image.getWidth() / 2;
      int y = image.getHeight() / 2;
      Gl2SmokePixels pixels = new Gl2SmokePixels(step, mid, x -> image.getPixelRGBA(x, y) & 255);
      if (step == 1) {
        System.out.println("CBBG GL2 demo divider=" + pixels.divider + " varied=" + pixels.varied);
      }
      if (!pixels.check(step)) return false;
      image.writeToFile(new File(capture));
      return true;
    }
  }
}
