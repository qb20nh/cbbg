package com.qb20nh.cbbg.lib.internal;

import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.NullMarked;

/** Render-thread state shared by the library marker and CBBG's presentation hooks. */
@NullMarked
@ApiStatus.Internal
public final class FrameDitheringState {
  private static final ThreadLocal<Boolean> QUANTIZED = ThreadLocal.withInitial(() -> false);

  private FrameDitheringState() {}

  public static void markAlreadyQuantized() {
    QUANTIZED.set(true);
  }

  /** Returns the current render thread's presentation decision. */
  public static boolean isAlreadyQuantized() {
    return QUANTIZED.get();
  }

  /** Called by the presenting renderer at frame start, including after a skipped presentation. */
  public static void beginFrame() {
    QUANTIZED.set(false);
  }
}
