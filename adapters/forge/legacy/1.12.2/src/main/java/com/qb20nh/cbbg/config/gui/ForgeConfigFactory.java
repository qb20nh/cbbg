package com.qb20nh.cbbg.config.gui;

import java.util.Collections;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraftforge.fml.client.IModGuiFactory;

public final class ForgeConfigFactory implements IModGuiFactory {
  public void initialize(Minecraft client) {}

  public boolean hasConfigGui() {
    return true;
  }

  public GuiScreen createConfigGui(GuiScreen parent) {
    return new ForgeConfigScreen(parent);
  }

  public Set<RuntimeOptionCategoryElement> runtimeGuiCategories() {
    return Collections.emptySet();
  }
}
