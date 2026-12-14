package com.qb20nh.cbbg.parity;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.qb20nh.cbbg.parity.mixin.CreateWorldInvoker;
import com.terraformersmc.modmenu.api.ModMenuApi;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

/** Exercises the installed Java 8 client without linking to optimized mod internals. */
public final class ClassicPackagedSmoke implements ClientModInitializer {
  private static int presentations;
  private int stage;
  private Screen parent;
  private int last;
  private CompletableFuture<?> reload;

  public static void presented() {
    presentations++;
  }

  @Override
  public void onInitializeClient() {
    ClientTickEvents.END_CLIENT_TICK.register(this::tick);
  }

  private void tick(Minecraft client) {
    if (client.getOverlay() != null || stage > 5) return;
    if (parent != null) {
      client.setScreen(parent);
    }
    if (stage == 0 && client.screen instanceof TitleScreen) {
      startWorld(client);
      return;
    }
    if (client.player == null || client.screen != null || presentations - last < 30) return;
    last = presentations;
    if (stage == 1) {
      stage++;
      reload = client.reloadResourcePacks();
      return;
    }
    if (!reload.isDone()) return;
    reload.join();
    checkFrame(client.getMainRenderTarget());
    if (stage == 5) {
      stage++;
      System.out.println("CBBG_CLASSIC_SMOKE_PASS presentations=" + presentations);
      client.stop();
      return;
    }
    String mode = "enabled";
    if (stage == 2) {
      mode = "disabled";
    } else if (stage == 3) {
      mode = "demo";
    }
    stage++;
    client.player.chat("/cbbg mode set " + mode);
  }

  private void startWorld(Minecraft client) {
    if (parent == null && FabricLoader.getInstance().isModLoaded("modmenu")) {
      parent = client.screen;
      openSettings(client);
      return;
    }
    parent = null;
    FabricLoader loader = FabricLoader.getInstance();
    System.out.println(
        "CBBG_CLASSIC_OPENGL "
            + GL11.glGetString(GL11.GL_RENDERER)
            + " / "
            + GL11.glGetString(GL11.GL_VERSION)
            + " sodium="
            + loader.isModLoaded("sodium"));
    CreateWorldScreen form = CreateWorldScreen.create(client.screen);
    client.setScreen(form);
    stage++;
    ((CreateWorldInvoker) form).cbbg$create();
  }

  private void checkFrame(RenderTarget target) {
    int expected = stage == 3 ? GL11.GL_RGBA8 : GL30.GL_RGBA16F;
    if (textureFormat(target) != expected) {
      throw new IllegalStateException("Wrong format at " + stage);
    }
    if (stage == 2 || stage == 3) {
      try (NativeImage image = Screenshot.takeScreenshot(target.width, target.height, target)) {
        image.writeToFile(new File(stage == 2 ? "enabled.png" : "disabled.png"));
      } catch (IOException failure) {
        throw new UncheckedIOException(failure);
      }
    }
    if (stage == 4) checkDemo(target);
  }

  private static void openSettings(Minecraft client) {
    Screen parent = client.screen;
    ModMenuApi api =
        FabricLoader.getInstance().getEntrypointContainers("modmenu", ModMenuApi.class).stream()
            .filter(entry -> entry.getProvider().getMetadata().getId().equals("cbbg"))
            .findFirst()
            .orElseThrow(IllegalStateException::new)
            .getEntrypoint();
    Screen settings = api.getModConfigScreenFactory().create(parent);
    client.setScreen(settings);
    if (settings == null || client.screen != settings)
      throw new IllegalStateException("Settings missing");
  }

  private static void checkDemo(RenderTarget target) {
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
    try (NativeImage image = Screenshot.takeScreenshot(target.width, target.height, target)) {
      int mid = image.getWidth() / 2;
      int y = image.getHeight() / 2;
      int divider = image.getPixelRGBA(mid, y) & 255;
      int first = image.getPixelRGBA(mid + 2, y) & 255;
      boolean varied = false;
      for (int x = 2; x < mid - 2; x++) {
        int left = image.getPixelRGBA(x, y) & 255;
        int right = image.getPixelRGBA(mid + x, y) & 255;
        if (left != 64 || right < 62 || right > 65)
          throw new IllegalStateException("Wrong demo pixel");
        varied |= right != first;
      }
      if (!varied || divider < 189 || divider > 193)
        throw new IllegalStateException("Missing demo split");
    }
  }

  private static int textureFormat(RenderTarget target) {
    int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
    try {
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, target.getColorTextureId());
      return GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT);
    } finally {
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous);
    }
  }
}
