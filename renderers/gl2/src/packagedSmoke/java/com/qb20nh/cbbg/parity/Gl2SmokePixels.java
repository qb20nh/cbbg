package com.qb20nh.cbbg.parity;

import java.util.function.IntUnaryOperator;
import org.jspecify.annotations.NullMarked;

@NullMarked
final class Gl2SmokePixels {
  final int divider;
  final boolean varied;
  private final boolean leftVaried;
  private final int first;

  Gl2SmokePixels(int step, int mid, IntUnaryOperator row) {
    divider = row.applyAsInt(mid);
    int left = row.applyAsInt(2);
    first = row.applyAsInt(mid + 2);
    boolean leftVaried = false;
    boolean varied = false;
    for (int x = 2; x < mid - 2; x++) {
      int before = row.applyAsInt(x);
      leftVaried |= before != left;
      if ((step == 1 || step == 2) && before != 64) {
        throw new IllegalStateException("Unexpected noise on undithered half");
      }
      int red = row.applyAsInt(mid + x);
      if (red < 62 || red > 65) throw new IllegalStateException("Invalid dithered pixel");
      varied |= red != first;
    }
    this.leftVaried = leftVaried;
    this.varied = varied;
  }

  boolean check(int step) {
    switch (step) {
      case 0:
      case 3:
        return leftVaried && varied;
      case 1:
        checkDemo();
        break;
      case 2:
        if (varied || first != 64) throw new IllegalStateException("Noise while disabled");
        break;
      default:
        throw new IllegalArgumentException("Unexpected smoke step " + step);
    }
    return true;
  }

  private void checkDemo() {
    if (!varied || divider < 189 || divider > 193) {
      throw new IllegalStateException("Missing demo noise or divider");
    }
  }
}
