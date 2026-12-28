package com.qb20nh.cbbg.loading;

import com.qb20nh.cbbg.config.CbbgConfig;
import java.io.File;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Common FML hooks shared across the two legacy loader namespaces. */
public abstract class LegacyLoadingPlugin {
  public String[] getASMTransformerClass() {
    return new String[0];
  }

  public String getModContainerClass() {
    return null;
  }

  public String getSetupClass() {
    return null;
  }

  public String getAccessTransformerClass() {
    return null;
  }

  protected static void configureClient(Map<String, Object> data) {
    File game = (File) data.get("mcLocation");
    CbbgConfig.configure(
        game.toPath().resolve("config/cbbg.json"),
        (message, failure) -> Logger.getLogger("cbbg").log(Level.WARNING, message, failure));
    CbbgConfig.get();
  }
}
