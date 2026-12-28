package com.qb20nh.cbbg.api;

import com.qb20nh.cbbg.lib.internal.FrameDitheringState;

/** Coordinates automatic presentation with a renderer that already quantized this frame. */
public final class FrameDithering {
  private FrameDithering() {}

  /**
   * Ask CBBG to present this frame unchanged. Call on the render thread after quantization and
   * before presentation. Repeated calls are harmless. Explicit dither passes are unaffected.
   */
  public static void markAlreadyQuantized() {
    FrameDitheringState.markAlreadyQuantized();
  }
}
