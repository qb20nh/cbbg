package com.qb20nh.cbbg.config.gui;

import cpw.mods.fml.client.IModGuiFactory;
import java.util.Collections;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;

public final class ForgeConfigFactory implements IModGuiFactory {
  public void initialize(Minecraft client) {}

  public Class<? extends GuiScreen> mainConfigGuiClass() {
    return ForgeConfigScreen.class;
  }

  public Set<RuntimeOptionCategoryElement> runtimeGuiCategories() {
    return Collections.emptySet();
  }

  public RuntimeOptionGuiHandler getHandlerFor(RuntimeOptionCategoryElement element) {
    return null;
  }
}
