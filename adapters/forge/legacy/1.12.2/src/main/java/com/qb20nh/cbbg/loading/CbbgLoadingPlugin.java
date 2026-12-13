package com.qb20nh.cbbg.loading;

import com.qb20nh.cbbg.config.CbbgConfig;
import java.io.File;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.minecraftforge.fml.relauncher.FMLLaunchHandler;
import net.minecraftforge.fml.relauncher.IFMLLoadingPlugin;

@IFMLLoadingPlugin.MCVersion("1.12.2")
@IFMLLoadingPlugin.TransformerExclusions("com.qb20nh.cbbg.loading")
public final class CbbgLoadingPlugin implements IFMLLoadingPlugin {
  @Override
  public String[] getASMTransformerClass() {
    return new String[0];
  }

  @Override
  public String getModContainerClass() {
    return null;
  }

  @Override
  public String getSetupClass() {
    return null;
  }

  @Override
  public String getAccessTransformerClass() {
    return null;
  }

  @Override
  public void injectData(Map<String, Object> data) {
    if (!FMLLaunchHandler.side().isClient()) return;
    File game = (File) data.get("mcLocation");
    CbbgConfig.configure(
        game.toPath().resolve("config/cbbg.json"),
        (message, failure) -> Logger.getLogger("cbbg").log(Level.WARNING, message, failure));
    CbbgConfig.get();
  }
}
