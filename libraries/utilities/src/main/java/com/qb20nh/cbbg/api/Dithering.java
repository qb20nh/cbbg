package com.qb20nh.cbbg.api;

/** CPU conversion from linear RGBA floats to dithered RGBA8 pixels. */
public final class Dithering {
  private Dithering() {}

  /**
   * Preserves row order and quantizes alpha without noise. RGB follows CBBG's shader. Coordinates
   * use pixel centers; upload the same noise frame for equivalent GPU processing.
   */
  public static byte[] rgba8(
      float[] source, int width, int height, NoiseVolume noise, int frame, DitherOptions options) {
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("Image dimensions must be positive");
    }
    int length = Math.multiplyExact(Math.multiplyExact(width, height), 4);
    if (source.length != length) {
      throw new IllegalArgumentException("Expected four floats per pixel");
    }
    byte[] output = new byte[length];
    int middle = width / 2;
    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        int offset = (y * width + x) * 4;
        int nx = (int) Math.floor((x + 0.5f) * options.scaleX());
        int ny = (int) Math.floor((y + 0.5f) * options.scaleY());
        int pixel = noise.pixelABGR(nx, ny, frame);
        float strength = options.demo() && x < middle ? 0 : options.strength();
        quantizePixel(source, output, offset, pixel, strength, options.demo() && x == middle);
      }
    }
    return output;
  }

  private static void quantizePixel(
      float[] source, byte[] output, int offset, int pixel, float strength, boolean invertRgb) {
    for (int channel = 0; channel < 4; channel++) {
      float value = source[offset + channel];
      if (!Float.isFinite(value)) {
        throw new IllegalArgumentException("Image components must be finite");
      }
      boolean rgb = channel < 3;
      if (rgb) value = Math.max(0, Math.min(1, value));
      float amount = ((pixel >>> (channel * 8) & 255) * (1f / 255f) - 0.5f) * strength;
      // RGB follows GLSL float arithmetic. Alpha retains its independent CPU rounding.
      double rounded = rgb ? value * 255f + amount + 0.5f : value * 255.0 + 0.5;
      int quantized = Math.max(0, Math.min(255, (int) Math.floor(rounded)));
      output[offset + channel] = (byte) (rgb && invertRgb ? 255 - quantized : quantized);
    }
  }
}
