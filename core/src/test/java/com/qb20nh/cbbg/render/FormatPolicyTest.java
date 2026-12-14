package com.qb20nh.cbbg.render;

import static org.junit.jupiter.api.Assertions.*;

import com.qb20nh.cbbg.config.CbbgConfig.PixelFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

@NullMarked
class FormatPolicyTest {
  @Test
  void halfPrecisionFailureIsFatal() {
    assertThrows(
        IllegalStateException.class,
        () -> FormatPolicy.effective(PixelFormat.RGBA16F, format -> false));
    assertEquals(PixelFormat.RGBA16F, FormatPolicy.effective(PixelFormat.RGBA16F, format -> true));
    IllegalStateException failure = new IllegalStateException("probe");
    assertSame(
        failure,
        assertThrows(
            IllegalStateException.class,
            () ->
                FormatPolicy.effective(
                    PixelFormat.RGBA16F,
                    format -> {
                      throw failure;
                    })));
  }

  @Test
  void legacyRequestsOnlyProbeHalfPrecision() {
    List<PixelFormat> probes = new ArrayList<>();
    assertEquals(
        PixelFormat.RGBA8,
        FormatPolicy.effective(
            null,
            format -> {
              probes.add(format);
              return false;
            }));
    assertEquals(
        PixelFormat.RGBA8,
        FormatPolicy.effective(
            PixelFormat.RGBA8,
            format -> {
              probes.add(format);
              return false;
            }));
    assertTrue(probes.isEmpty());
    FormatPolicy.effective(
        PixelFormat.RGBA32F,
        format -> {
          probes.add(format);
          return true;
        });
    assertEquals(Collections.singletonList(PixelFormat.RGBA16F), probes);
  }
}
