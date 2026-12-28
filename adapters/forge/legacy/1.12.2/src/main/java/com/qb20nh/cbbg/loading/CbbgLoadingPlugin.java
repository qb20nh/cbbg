package com.qb20nh.cbbg.loading;

import java.util.Map;
import net.minecraftforge.fml.relauncher.FMLLaunchHandler;
import net.minecraftforge.fml.relauncher.IFMLLoadingPlugin;

@IFMLLoadingPlugin.MCVersion("1.12.2")
@IFMLLoadingPlugin.TransformerExclusions("com.qb20nh.cbbg.loading")
public final class CbbgLoadingPlugin extends LegacyLoadingPlugin implements IFMLLoadingPlugin {
  @Override
  public void injectData(Map<String, Object> data) {
    if (FMLLaunchHandler.side().isClient()) configureClient(data);
  }
}
