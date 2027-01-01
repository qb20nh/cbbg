package com.qb20nh.cbbg.render.stbn;

import com.mojang.blaze3d.platform.NativeImage;
import com.qb20nh.cbbg.Cbbg;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@NullMarked
public class STBNLoader {

  private STBNLoader() {}

  public static NativeImage @Nullable [] loadOrGenerate(
      int width, int height, int frames, long seed, STBNGenerator.@Nullable STBNFields fields) {
    if (fields == null) return STBNCache.loadFromCache(width, height, frames, seed);
    NativeImage[] generated = generateFramesFromFields(fields, width, height, frames);
    Cbbg.LOGGER.info("STBN Images generated from math fields.");
    STBNCache.saveToCache(generated, width, height, frames, seed);
    return generated;
  }

  private static NativeImage[] generateFramesFromFields(
      STBNGenerator.STBNFields fields, int width, int height, int frames) {
    NativeImage[] images = new NativeImage[frames];
    for (int z = 0; z < frames; z++) {
      images[z] = new NativeImage(width, height, false);
      for (int y = 0; y < height; y++) {
        for (int x = 0; x < width; x++) {
          images[z].setPixel(x, y, fields.volume().pixelABGR(x, y, z));
        }
      }
    }
    return images;
  }

  public static boolean isCacheValid(int w, int h, int d) {
    return STBNCache.isCacheValid(w, h, d);
  }

  public static boolean isCacheValid(int w, int h, int d, long seed) {
    return STBNCache.isCacheValid(w, h, d, seed);
  }

  public static void clearCacheExceptDefaults() {
    STBNCache.clearCacheExceptDefaults();
  }
}
