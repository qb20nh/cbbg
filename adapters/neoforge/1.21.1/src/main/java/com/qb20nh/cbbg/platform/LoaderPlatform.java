package com.qb20nh.cbbg.platform;

import java.nio.file.Path;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.fml.loading.LoadingModList;
import org.jspecify.annotations.NullMarked;

/** Loader services used by shared cache and optional-mod code. */
@NullMarked
public final class LoaderPlatform {
  private LoaderPlatform() {}

  public static Path gameDirectory() {
    return FMLPaths.GAMEDIR.get();
  }

  public static boolean isModLoaded(String id) {
    return LoadingModList.get().getModFileById(id) != null;
  }
}
