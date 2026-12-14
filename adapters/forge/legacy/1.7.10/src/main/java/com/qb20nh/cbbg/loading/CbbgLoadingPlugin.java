package com.qb20nh.cbbg.loading;

import com.gtnewhorizon.gtnhmixins.IEarlyMixinLoader;
import cpw.mods.fml.relauncher.FMLLaunchHandler;
import cpw.mods.fml.relauncher.IFMLLoadingPlugin;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

@IFMLLoadingPlugin.MCVersion("1.7.10")
@IFMLLoadingPlugin.TransformerExclusions("com.qb20nh.cbbg.loading")
public final class CbbgLoadingPlugin extends LegacyLoadingPlugin
    implements IFMLLoadingPlugin, IEarlyMixinLoader {
  @Override
  public void injectData(Map<String, Object> data) {
    if (FMLLaunchHandler.side().isClient()) configureClient(data);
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
