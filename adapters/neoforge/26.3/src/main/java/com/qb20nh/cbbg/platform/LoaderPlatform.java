package com.qb20nh.cbbg.platform;

import java.nio.file.Path;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import org.jspecify.annotations.NullMarked;

@NullMarked
public final class LoaderPlatform {
  private LoaderPlatform() {}

  public static Path gameDirectory() {
    return FMLPaths.GAMEDIR.get();
  }

  public static boolean isModLoaded(String id) {
    return ModList.get().isLoaded(id);
  }
}
