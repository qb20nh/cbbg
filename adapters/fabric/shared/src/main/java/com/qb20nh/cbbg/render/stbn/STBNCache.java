package com.qb20nh.cbbg.render.stbn;

import com.mojang.blaze3d.platform.NativeImage;
import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.platform.LoaderPlatform;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Platform paths and diagnostics for the shared cache implementation. */
@NullMarked
public final class STBNCache {
  private static final Logger LOGGER = LoggerFactory.getLogger("cbbg-cache");
  public static final Path CACHE_DIR = LoaderPlatform.gameDirectory().resolve(".cbbg");
  public static final String HASH_FILE_FMT = NoiseCache.HASH_FILE_FMT;
  public static final String IMAGE_BASE_FMT = NoiseCache.IMAGE_BASE_FMT;
  private static final NoiseCache CACHE = new NoiseCache(CACHE_DIR, LOGGER::warn);

  private STBNCache() {}

  public static boolean isCacheValid(int w, int h, int d) {
    return isCacheValid(w, h, d, CbbgConfig.get().stbnSeed());
  }

  public static boolean isCacheValid(int w, int h, int d, long seed) {
    return CACHE.isCacheValid(w, h, d, seed);
  }

  public static String calculateSHA256(byte[] data) throws NoSuchAlgorithmException {
    return NoiseCache.calculateSHA256(data);
  }

  // A miss tells ClassicNoise to regenerate. An empty array would be uploaded as a texture.
  static NativeImage @Nullable [] loadFromCache(int w, int h, int d, long seed) {
    NativeImage[] images = new NativeImage[d];
    try {
      Map<String, String> hashes = NoiseCache.readHashes(CACHE_DIR, w, h, d, seed);
      int loaded = 0;
      while (loaded < d) {
        String name = String.format(IMAGE_BASE_FMT, w, h, d, loaded) + ".png";
        String expectedHash = hashes.get(name);
        if (expectedHash == null) break;
        NativeImage image = loadCachedFrame(CACHE_DIR.resolve(name), expectedHash);
        if (image == null) break;
        images[loaded++] = image;
      }
      if (loaded == d) {
        LOGGER.info("STBN Frames loaded from cache.");
        return images;
      }
    } catch (Exception e) {
      LOGGER.warn("Failed to load STBN cache", e);
    }
    for (NativeImage image : images) {
      if (image != null) image.close();
    }
    // skipcq: JAVA-W1066
    return null;
  }

  private static @Nullable NativeImage loadCachedFrame(Path imageFile, String expectedHash)
      throws IOException, NoSuchAlgorithmException {
    if (!Files.isRegularFile(imageFile, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      return null;
    }

    byte[] imageBytes = Files.readAllBytes(imageFile);
    String actualHash = calculateSHA256(imageBytes);

    if (!actualHash.equalsIgnoreCase(expectedHash)) {
      return null;
    }

    return NativeImage.read(new ByteArrayInputStream(imageBytes));
  }

  static void saveToCache(NativeImage[] images, int w, int h, int d, long seed) {
    try {
      NoiseCache.saveFrames(
          CACHE_DIR, w, h, d, seed, (frame, path) -> images[frame].writeToFile(path));
    } catch (IOException | NoSuchAlgorithmException e) {
      LOGGER.warn("Failed to save STBN cache", e);
    }
  }

  static void clearCacheExceptDefaults() {
    try {
      NoiseCache.clearExceptDefaults(CACHE_DIR);
    } catch (IOException e) {
      LOGGER.warn("Failed to clear STBN cache", e);
    }
  }
}
