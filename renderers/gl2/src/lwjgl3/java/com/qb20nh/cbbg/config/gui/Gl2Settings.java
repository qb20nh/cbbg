package com.qb20nh.cbbg.config.gui;

import com.qb20nh.cbbg.config.CbbgConfig;
import java.util.Locale;
import java.util.function.DoubleConsumer;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@NullMarked
final class Gl2Settings {
  private Gl2Settings() {}

  static void cycleMode() {
    switch (CbbgConfig.get().mode()) {
      case ENABLED:
        CbbgConfig.setMode(CbbgConfig.Mode.DISABLED);
        break;
      case DISABLED:
        CbbgConfig.setMode(CbbgConfig.Mode.DEMO);
        break;
      case DEMO:
        CbbgConfig.setMode(CbbgConfig.Mode.ENABLED);
        break;
    }
  }

  static @Nullable Long parseSeed(String value) {
    try {
      return value.isEmpty() ? 0L : Long.parseLong(value);
    } catch (NumberFormatException invalid) {
      return null;
    }
  }

  enum Setting {
    STRENGTH("strength", 0.5, 4, v -> CbbgConfig.setStrength((float) v)),
    SIZE("size", 4, 8, v -> CbbgConfig.setStbnSize((int) v)),
    DEPTH("depth", 3, 7, v -> CbbgConfig.setStbnDepth((int) v));

    final String label;
    private final double min;
    private final double range;
    private final DoubleConsumer setter;

    Setting(String key, double min, double max, DoubleConsumer setter) {
      this.label = key + ".label";
      this.min = min;
      this.range = max - min;
      this.setter = setter;
    }

    double position(CbbgConfig config) {
      double current =
          this == STRENGTH
              ? config.strength()
              : Integer.numberOfTrailingZeros(
                  this == SIZE ? config.stbnSize() : config.stbnDepth());
      return (current - min) / range;
    }

    private double value(double position) {
      double current = min + position * range;
      return this == STRENGTH ? current : 1 << (int) Math.round(current);
    }

    String display(double position) {
      return this == STRENGTH
          ? String.format(Locale.ROOT, "%.2f", value(position))
          : Integer.toString((int) value(position));
    }

    void apply(double position) {
      setter.accept(value(position));
    }
  }
}
