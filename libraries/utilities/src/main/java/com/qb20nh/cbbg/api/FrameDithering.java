package com.qb20nh.cbbg.api;

/** Coordinates automatic presentation with a renderer that already quantized this frame. */
public final class FrameDithering {
  private static final ThreadLocal<Boolean> QUANTIZED = ThreadLocal.withInitial(() -> false);

  private FrameDithering() {}

  /**
   * Ask CBBG to present this frame unchanged. Call on the render thread after quantization and
   * before presentation. Repeated calls are harmless. Explicit dither passes are unaffected.
   */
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
