package com.qb20nh.cbbg.render;

import static com.qb20nh.cbbg.render.ForgeGl2Color.RGB10_A2;
import static com.qb20nh.cbbg.render.ForgeGl2Color.RGBA16F;
import static com.qb20nh.cbbg.render.ForgeGl2Color.RGBA8;
import static com.qb20nh.cbbg.render.ForgeGl2Color.UNAVAILABLE;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The selection tests run without a display. */
public final class ForgeGl2Parity {
  private ForgeGl2Parity() {}

  public static void main(String[] args) {
    order(true, true, RGBA16F, RGBA16F);
    order(true, true, RGB10_A2, RGBA16F, RGB10_A2);
    order(true, true, RGBA8, RGBA16F, RGB10_A2, RGBA8);
    order(true, false, RGBA8, RGBA16F, RGBA8);
    order(false, true, RGBA8, RGBA8);
    order(true, true, UNAVAILABLE, RGBA16F, RGB10_A2, RGBA8);
  }

  private static void order(
      boolean enabled, boolean opaqueMain, ForgeGl2Color expected, ForgeGl2Color... attempts) {
    List<ForgeGl2Color> actual = new ArrayList<>();
    ForgeGl2Color result =
        ForgeGl2Color.select(
            enabled,
            opaqueMain,
            format -> {
              actual.add(format);
              return format == expected;
            });
    if (result != expected || !actual.equals(Arrays.asList(attempts))) {
      throw new AssertionError("Expected " + expected + ", got " + result + " after " + actual);
    }
  }
}
