package com.qb20nh.cbbg.gametest;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.qb20nh.cbbg.api.DitherOptions;
import com.qb20nh.cbbg.api.Dithering;
import com.qb20nh.cbbg.api.NoiseVolume;
import com.qb20nh.cbbg.render.DitherPass;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/** Runs the same standalone GPU readbacks on each loader, one render-thread draw at a time. */
@NullMarked
public final class ReleaseUtilityProbe implements AutoCloseable {
  private final NoiseVolume volume = NoiseVolume.generate(4, 4, 2, 42);
  private final TextureTarget source = UtilitiesBackend.input(19, 4);
  private final UtilitiesBackend.Noise noise = UtilitiesBackend.noise(volume, 1);
  private final DitherPass pass = new DitherPass();
  private final ArrayDeque<DitherOptions> cases = new ArrayDeque<>();
  private @Nullable TextureTarget resized;

  public ReleaseUtilityProbe() {
    for (boolean demo : new boolean[] {false, true}) {
      for (float strength : new float[] {0, 1, 2, 4}) {
        for (float scale : new float[] {1, 0.5f, 0.7f, 6f / 19}) {
          cases.add(new DitherOptions(strength, scale, 1, demo));
        }
      }
    }
  }

  /** Call again only after the previous readback succeeds. Returns null after ownership checks. */
  public @Nullable CompletableFuture<@Nullable Void> drawNext() {
    if (resized != null) {
      ReleaseUtilityCalls.checkClosed(pass, resized, source, noise);
      return null;
    }
    DitherOptions options = cases.poll();
    if (options == null) {
      ReleaseUtilityCalls.resize(source, 3, 2);
      UtilitiesBackend.clear(source);
      options = new DitherOptions(2, 1, 1, false);
      resized = ReleaseUtilityCalls.render(pass, source, noise, options);
      return compare(resized, volume, options);
    }
    return compare(ReleaseUtilityCalls.render(pass, source, noise, options), volume, options);
  }

  @Override
  public void close() {
    pass.close();
    noise.close();
    source.destroyBuffers();
  }

  private static CompletableFuture<@Nullable Void> compare(
      TextureTarget output, NoiseVolume noise, DitherOptions options) {
    int width = output.width;
    int height = output.height;
    float[] source = new float[width * height * 4];
    Arrays.fill(source, 127f / 255);
    for (int i = 3; i < source.length; i += 4) source[i] = 1;
    byte[] expected = Dithering.rgba8(source, width, height, noise, 1, options);
    var completion = new CompletableFuture<@Nullable Void>();
    ReleaseUtilityCalls.capture(
        output,
        image -> {
          try (image) {
            for (int y = 0; y < height; y++) {
              for (int x = 0; x < width; x++) {
                int offset = ((height - 1 - y) * width + x) * 4;
                int pixel = ReleaseImagePixels.argb(image, x, y);
                for (int channel = 0; channel < 4; channel++) {
                  int shift = channel == 3 ? 24 : (2 - channel) * 8;
                  int actual = pixel >>> shift & 255;
                  if (actual != (expected[offset + channel] & 255)) {
                    throw new AssertionError(
                        "CPU/GPU utility mismatch at "
                            + x
                            + ","
                            + y
                            + " channel "
                            + channel
                            + ": "
                            + actual
                            + " versus "
                            + (expected[offset + channel] & 255));
                  }
                }
              }
            }
            completion.complete(null);
          } catch (Throwable failure) {
            completion.completeExceptionally(failure);
          }
        });
    return completion;
  }
}
