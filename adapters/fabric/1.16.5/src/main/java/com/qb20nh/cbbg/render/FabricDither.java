package com.qb20nh.cbbg.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.qb20nh.cbbg.LegacyCommandGrammar;
import com.qb20nh.cbbg.config.CbbgConfig;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.TranslatableComponent;

public final class FabricDither {
  private static final Gl2Dither RENDERER =
      new Gl2Dither(
          net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir().resolve(".cbbg"),
          GlStateManager::_activeTexture,
          GlStateManager::_bindTexture,
          FabricDither::generation);

  private FabricDither() {}

  private static void generation(boolean complete) {
    Minecraft client = Minecraft.getInstance();
    CbbgConfig config = CbbgConfig.get();
    String event = complete ? "complete" : "generating";
    if (config.notifyChat() && client.level != null) {
      client.gui.getChat().addMessage(new TranslatableComponent("cbbg.chat.stbn." + event));
    }
    if (config.notifyToast()) {
      SystemToast.add(
          client.getToasts(),
          SystemToast.SystemToastIds.TUTORIAL_HINT,
          new TranslatableComponent("cbbg.toast.stbn.title"),
          new TranslatableComponent("cbbg.toast.stbn." + event));
    }
  }

  public static boolean command(String input) {
    return LegacyCommandGrammar.execute(
        input,
        true,
        new LegacyCommandGrammar.Feedback() {
          @Override
          public Object translate(String key) {
            return new TranslatableComponent(key);
          }

          @Override
          public void send(boolean error, String key, Object... args) {
            TranslatableComponent message = new TranslatableComponent(key, args);
            if (error) message.withStyle(ChatFormatting.RED);
            Minecraft.getInstance().gui.getChat().addMessage(message);
          }
        },
        RENDERER::regenerate,
        RENDERER::reload);
  }

  public static void tick() {
    FabricFramebuffers.tick(Minecraft.getInstance().getMainRenderTarget());
    RENDERER.tick();
  }

  public static Gl2Dither renderer() {
    return RENDERER;
  }

  public static void screenshot(RenderTarget source, Runnable read) {
    if (source != Minecraft.getInstance().getMainRenderTarget()
        || CbbgConfig.get().mode() == CbbgConfig.Mode.DISABLED) {
      read.run();
      return;
    }
    Gl2Screenshot.read(
        source.getColorTextureId(),
        source.width,
        source.height,
        RENDERER,
        GlStateManager::_activeTexture,
        GlStateManager::_bindTexture,
        read);
  }
}
