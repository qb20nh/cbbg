package com.qb20nh.cbbg.gametest;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.qb20nh.cbbg.api.DitherOptions;
import com.qb20nh.cbbg.render.DitherPass;
import java.util.Objects;
import java.util.function.Consumer;
import net.minecraft.client.Screenshot;
import org.jspecify.annotations.NullMarked;

@NullMarked
final class ReleaseUtilityCalls {
  private ReleaseUtilityCalls() {}

  static TextureTarget render(
      DitherPass pass, TextureTarget source, UtilitiesBackend.Noise noise, DitherOptions options) {
    return pass.render(Objects.requireNonNull(source.getColorTextureView()), noise.view(), options);
  }

  static void resize(TextureTarget source, int width, int height) {
    source.resize(width, height);
  }

  static void checkClosed(
      DitherPass pass, TextureTarget output, TextureTarget source, UtilitiesBackend.Noise noise) {
    var owned = Objects.requireNonNull(output.getColorTexture());
    var view = Objects.requireNonNull(output.getColorTextureView());
    var input = Objects.requireNonNull(source.getColorTextureView());
    expectInvalid(() -> pass.render(view, noise.view(), 1, 1, 1, false));
    expectInvalid(() -> pass.render(input, view, 1, 1, 1, false));
    expectInvalid(() -> pass.render(input, noise.view(), Float.NaN, 1, 1, false));
    expectInvalid(() -> pass.render(input, noise.view(), 1, 0, 1, false));
    if (owned.isClosed()) throw new AssertionError("Invalid inputs destroyed the previous output");
    pass.close();
    if (!owned.isClosed()) throw new AssertionError("Utility pass retained its output");
    if (noise.texture().isClosed()
        || noise.view().isClosed()
        || Objects.requireNonNull(source.getColorTexture()).isClosed()) {
      throw new AssertionError("Utility pass closed externally owned input textures");
    }
  }

  private static void expectInvalid(Runnable draw) {
    try {
      draw.run();
    } catch (IllegalArgumentException expected) {
      return;
    }
    throw new AssertionError("Invalid utility pass accepted");
  }

  static void capture(TextureTarget output, Consumer<NativeImage> consumer) {
    Screenshot.takeScreenshot(output, consumer);
  }
}
