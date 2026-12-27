package com.qb20nh.cbbg.render;

import com.mojang.blaze3d.platform.GlStateManager;
import com.qb20nh.cbbg.LegacyCommandGrammar;
import com.qb20nh.cbbg.config.CbbgConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.toasts.SystemToast;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.util.text.TextFormatting;
import net.minecraft.util.text.TranslationTextComponent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientChatEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLPaths;

@Mod.EventBusSubscriber(modid = "cbbg", value = Dist.CLIENT)
public final class ForgeDither {
  static final ForgeGl2Dither RENDERER =
      new ForgeGl2Dither(
          FMLPaths.GAMEDIR.get().resolve(".cbbg"),
          GlStateManager::_activeTexture,
          GlStateManager::_bindTexture,
          ForgeDither::generation,
          ForgeDither::allowsPackedMain);

  private ForgeDither() {}

  private static boolean allowsPackedMain() {
    // Fabulous forces main alpha to 1.0, but camera post effects may sample it.
    return Minecraft.getInstance().gameRenderer.currentEffect() == null;
  }

  private static void generation(boolean complete) {
    Minecraft client = Minecraft.getInstance();
    CbbgConfig config = CbbgConfig.get();
    String event = complete ? "complete" : "generating";
    if (config.notifyChat() && client.level != null) {
      client.gui.getChat().addMessage(new TranslationTextComponent("cbbg.chat.stbn." + event));
    }
    if (config.notifyToast()) {
      SystemToast.add(
          client.getToasts(),
          SystemToast.Type.TUTORIAL_HINT,
          new TranslationTextComponent("cbbg.toast.stbn.title"),
          new TranslationTextComponent("cbbg.toast.stbn." + event));
    }
  }

  @SubscribeEvent
  public static void command(ClientChatEvent event) {
    if (LegacyCommandGrammar.execute(
        event.getMessage(),
        true,
        new LegacyCommandGrammar.Feedback() {
          @Override
          public Object translate(String key) {
            return new TranslationTextComponent(key);
          }

          @Override
          public void send(boolean error, String key, Object... args) {
            TranslationTextComponent message = new TranslationTextComponent(key, args);
            if (error) message.withStyle(TextFormatting.RED);
            Minecraft.getInstance().gui.getChat().addMessage(message);
          }
        },
        RENDERER::regenerate,
        RENDERER::reload)) event.setCanceled(true);
  }

  @SubscribeEvent
  public static void tick(TickEvent.RenderTickEvent event) {
    if (event.phase != TickEvent.Phase.START) return;
    ForgeFramebuffers.tick(Minecraft.getInstance().getMainRenderTarget());
    RENDERER.tick();
  }

  public static Gl2Dither renderer() {
    return RENDERER;
  }

  public static void screenshot(Framebuffer source, Runnable read) {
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
