package com.qb20nh.cbbg;

import net.minecraftforge.client.ClientCommandHandler;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;

@Mod(
    modid = "cbbg",
    version = BuildInfo.VERSION,
    useMetadata = true,
    clientSideOnly = true,
    guiFactory = "com.qb20nh.cbbg.config.gui.ForgeConfigFactory",
    dependencies = "required-after:mixinbooter@[" + BuildInfo.MIXIN_BOOTER + ",)")
public final class CbbgForge {
  // The core plugin configures CBBG before Minecraft allocates its main target.
  @Mod.EventHandler
  public void initialize(FMLInitializationEvent event) {
    if (event.getSide().isClient())
      ClientCommandHandler.instance.registerCommand(new ForgeCommand());
  }
}
