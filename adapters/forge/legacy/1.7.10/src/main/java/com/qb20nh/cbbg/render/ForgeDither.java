package com.qb20nh.cbbg.render;

import com.qb20nh.cbbg.config.CbbgConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.util.ChatComponentTranslation;
import net.minecraft.util.EnumChatFormatting;
import org.lwjgl.opengl.GL11;

/** Minecraft 1.7.10 services for the shared GL2 renderer; notifications use chat. */
public final class ForgeDither {
  static final ForgeGl2Dither RENDERER =
      new ForgeGl2Dither(
          Minecraft.getMinecraft().mcDataDir.toPath().resolve(".cbbg"),
          OpenGlHelper::setActiveTexture,
          texture -> GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture),
          ForgeDither::generation,
          ForgeDither::allowsPackedMain);

  private ForgeDither() {}

  private static boolean allowsPackedMain() {
    Minecraft client = Minecraft.getMinecraft();
    // GUI enchantment glint and both TNT renderers use DST_ALPHA in this version.
    return client.theWorld == null
        && client.currentScreen instanceof GuiMainMenu
        && client.entityRenderer != null
        && client.entityRenderer.getShaderGroup() == null;
  }

  public static Gl2Dither renderer() {
    return RENDERER;
  }

  private static void generation(boolean complete) {
    Minecraft client = Minecraft.getMinecraft();
    if (!CbbgConfig.get().notifyChat() || client.theWorld == null) return;
    ChatComponentTranslation message =
        new ChatComponentTranslation("cbbg.chat.stbn." + (complete ? "complete" : "generating"));
    message
        .getChatStyle()
        .setColor(complete ? EnumChatFormatting.GREEN : EnumChatFormatting.YELLOW);
    client.ingameGUI.getChatGUI().printChatMessage(message);
  }
}
