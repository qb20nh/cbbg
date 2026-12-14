package com.qb20nh.cbbg.config.gui;

import com.qb20nh.cbbg.config.CbbgConfig;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Settings shared by the two incompatible Forge config element APIs. */
final class LegacySetting<T> {
  final String name;
  final String key;
  final T defaultValue;
  final Supplier<T> read;
  final Consumer<T> write;
  final String[] choices;
  final T min;
  final T max;

  private LegacySetting(
      String name,
      T defaultValue,
      Supplier<T> read,
      Consumer<T> write,
      String[] choices,
      T min,
      T max) {
    this.name = name;
    this.key = languageKey(name);
    this.defaultValue = defaultValue;
    this.read = read;
    this.write = write;
    this.choices = choices;
    this.min = min;
    this.max = max;
  }

  private static String languageKey(String name) {
    if (name.equals("mode")) return "cbbg.config.mode";
    if (name.startsWith("notify_")) return "cbbg.config." + name.replace('_', '.');
    return "cbbg.config." + name + ".label";
  }

  static String choiceKey(String name, Object value) {
    if (name.equals("mode")) return "cbbg.mode." + value;
    if (value instanceof Boolean) return (Boolean) value ? "options.on" : "options.off";
    return String.valueOf(value);
  }

  static Object nextChoice(Object value, String[] validValues) {
    if (value instanceof Boolean) return !((Boolean) value);
    List<String> choices = Arrays.asList(validValues);
    return choices.get((choices.indexOf(value) + 1) % choices.size());
  }

  static LegacySetting<String> mode() {
    return new LegacySetting<>(
        "mode",
        "enabled",
        () -> CbbgConfig.get().mode().getSerializedName(),
        value -> CbbgConfig.setMode(CbbgConfig.Mode.valueOf(value.toUpperCase(Locale.ROOT))),
        new String[] {"enabled", "demo", "disabled"},
        null,
        null);
  }

  static LegacySetting<Double> strength() {
    return new LegacySetting<>(
        "strength",
        1.0,
        () -> (double) CbbgConfig.get().strength(),
        value -> CbbgConfig.setStrength(value.floatValue()),
        null,
        0.5,
        4.0);
  }

  static LegacySetting<String> size() {
    return new LegacySetting<>(
        "size",
        "128",
        () -> Integer.toString(CbbgConfig.get().stbnSize()),
        value -> CbbgConfig.setStbnSize(Integer.parseInt(value)),
        new String[] {"16", "32", "64", "128", "256"},
        null,
        null);
  }

  static LegacySetting<String> depth() {
    return new LegacySetting<>(
        "depth",
        "64",
        () -> Integer.toString(CbbgConfig.get().stbnDepth()),
        value -> CbbgConfig.setStbnDepth(Integer.parseInt(value)),
        new String[] {"8", "16", "32", "64", "128"},
        null,
        null);
  }

  static LegacySetting<String> seed() {
    return new LegacySetting<>(
        "seed",
        "0",
        () -> Long.toString(CbbgConfig.get().stbnSeed()),
        value -> CbbgConfig.setStbnSeed(value.isEmpty() ? 0 : Long.parseLong(value)),
        null,
        null,
        null);
  }

  static LegacySetting<Boolean> notifyChat() {
    return new LegacySetting<>(
        "notify_chat",
        true,
        () -> CbbgConfig.get().notifyChat(),
        CbbgConfig::setNotifyChat,
        null,
        null,
        null);
  }

  static LegacySetting<Boolean> notifyToast() {
    return new LegacySetting<>(
        "notify_toast",
        true,
        () -> CbbgConfig.get().notifyToast(),
        CbbgConfig::setNotifyToast,
        null,
        null,
        null);
  }

  String tooltip() {
    if (name.equals("mode"))
      return "cbbg.config.mode.tooltip." + CbbgConfig.get().mode().getSerializedName();
    if (name.equals("size") || name.equals("depth") || name.equals("seed")) {
      return "cbbg.config.tooltip.stbn_" + name;
    }
    if (name.equals("strength")) return "cbbg.config.tooltip.strength";
    return key;
  }

  static boolean validSeed(String value) {
    if (value.isEmpty()) return true;
    if (!value.matches("-?[0-9]+")) return false;
    try {
      Long.parseLong(value);
      return true;
    } catch (NumberFormatException invalid) {
      return false;
    }
  }
}
