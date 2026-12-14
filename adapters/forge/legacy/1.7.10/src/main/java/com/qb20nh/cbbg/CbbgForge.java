package com.qb20nh.cbbg;

import com.qb20nh.cbbg.compat.AngelicaCompat;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import net.minecraftforge.client.ClientCommandHandler;

@Mod(
    modid = "cbbg",
    version = BuildInfo.VERSION,
    useMetadata = true,
    guiFactory = "com.qb20nh.cbbg.config.gui.ForgeConfigFactory",
    dependencies = "required-after:unimixins@[" + BuildInfo.UNIMIXINS + ",)")
public final class CbbgForge {
  // The core plugin initializes configuration before Minecraft allocates its main target.
  @Mod.EventHandler
  public void initialize(FMLInitializationEvent event) {
    if (event.getSide().isClient()) {
      AngelicaCompat.initialize(Loader.isModLoaded("angelica"));
      ClientCommandHandler.instance.registerCommand(new ForgeCommand());
    }
  }
}
