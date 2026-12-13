package com.qb20nh.cbbg.loading;

import com.gtnewhorizon.gtnhmixins.IEarlyMixinLoader;
import com.qb20nh.cbbg.config.CbbgConfig;
import cpw.mods.fml.relauncher.FMLLaunchHandler;
import cpw.mods.fml.relauncher.IFMLLoadingPlugin;
import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

@IFMLLoadingPlugin.MCVersion("1.7.10")
@IFMLLoadingPlugin.TransformerExclusions("com.qb20nh.cbbg.loading")
public final class CbbgLoadingPlugin implements IFMLLoadingPlugin, IEarlyMixinLoader {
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

  @Override
  public String getMixinConfig() {
    return "cbbg.forge.mixins.json";
  }

  @Override
  public List<String> getMixins(Set<String> coreMods) {
    return Collections.emptyList();
  }
}
