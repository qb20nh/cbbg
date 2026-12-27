package com.qb20nh.cbbg.render;

import com.qb20nh.cbbg.config.CbbgConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.toasts.GuiToast;
import net.minecraft.client.gui.toasts.IToast;
import net.minecraft.client.gui.toasts.SystemToast;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.EntityMinecartTNT;
import net.minecraft.entity.item.EntityTNTPrimed;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraft.util.text.TextFormatting;

/** Minecraft services for the shared renderer; vanilla owns toast drawing and timing. */
public final class ForgeDither {
  static final ForgeGl2Dither RENDERER =
      new ForgeGl2Dither(
          Minecraft.getMinecraft().gameDir.toPath().resolve(".cbbg"),
          GlStateManager::setActiveTexture,
          GlStateManager::bindTexture,
          ForgeDither::generation,
          ForgeDither::allowsPackedMain);

  private ForgeDither() {}

  private static boolean allowsPackedMain() {
    Minecraft client = Minecraft.getMinecraft();
    if (client.entityRenderer == null || client.entityRenderer.getShaderGroup() != null)
      return false;
    // Both TNT flash renderers blend with DST_ALPHA. Decide before the world draw.
    if (client.world != null) {
      for (Entity entity : client.world.loadedEntityList) {
        if (entity instanceof EntityTNTPrimed || entity instanceof EntityMinecartTNT) return false;
      }
    }
    return true;
  }

  public static Gl2Dither renderer() {
    return RENDERER;
  }

  private static void generation(boolean complete) {
    Minecraft client = Minecraft.getMinecraft();
    CbbgConfig config = CbbgConfig.get();
    String event = complete ? "complete" : "generating";
    if (config.notifyChat() && client.world != null) {
      TextComponentTranslation message = new TextComponentTranslation("cbbg.chat.stbn." + event);
      message.getStyle().setColor(complete ? TextFormatting.GREEN : TextFormatting.YELLOW);
      client.ingameGUI.getChatGUI().printChatMessage(message);
    }
    if (config.notifyToast()) {
      ITextComponent title = new TextComponentTranslation("cbbg.toast.stbn.title");
      ITextComponent message = new TextComponentTranslation("cbbg.toast.stbn." + event);
      GuiToast manager = client.getToastGui();
      GenerationToast toast = manager.getToast(GenerationToast.class, GenerationToast.class);
      if (toast == null) manager.add(new GenerationToast(title, message));
      else toast.nativeToast.setDisplayedText(title, message);
    }
  }

  private static final class GenerationToast implements IToast {
    private final SystemToast nativeToast;

    GenerationToast(ITextComponent title, ITextComponent message) {
      nativeToast = new SystemToast(SystemToast.Type.TUTORIAL_HINT, title, message);
    }

    @Override
    public Object getType() {
      return GenerationToast.class;
    }

    @Override
    public Visibility draw(GuiToast manager, long delta) {
      return nativeToast.draw(manager, delta);
    }
  }
}
