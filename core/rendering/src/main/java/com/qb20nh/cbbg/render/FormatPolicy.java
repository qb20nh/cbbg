package com.qb20nh.cbbg.render;

import com.qb20nh.cbbg.config.CbbgConfig.PixelFormat;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/** Format selection only; adapters own capability probes and allocation failures. */
public final class FormatPolicy {
  private FormatPolicy() {}

  static PixelFormat requestedFormat(@Nullable PixelFormat requested) {
    return requested == PixelFormat.RGBA16F || requested == PixelFormat.RGBA32F
        ? PixelFormat.RGBA16F
        : PixelFormat.RGBA8;
  }

  public static PixelFormat effective(
      @Nullable PixelFormat requested, Predicate<PixelFormat> supported) {
    if (requestedFormat(requested) == PixelFormat.RGBA8) {
      return PixelFormat.RGBA8;
    }
    if (!supported.test(PixelFormat.RGBA16F)) {
      throw new IllegalStateException("CBBG requires a renderable RGBA16F color attachment");
    }
    return PixelFormat.RGBA16F;
  }
}
