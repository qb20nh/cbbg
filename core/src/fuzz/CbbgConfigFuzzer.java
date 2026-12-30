package com.qb20nh.cbbg.config;

import com.code_intelligence.jazzer.api.FuzzedDataProvider;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class CbbgConfigFuzzer {
  private CbbgConfigFuzzer() {}

  public static void fuzzerTestOneInput(FuzzedDataProvider data) throws IOException {
    Path file = Files.createTempFile("cbbg-config-", ".json");
    try {
      Files.write(file, data.consumeRemainingAsBytes());
      List<Throwable> warnings = new ArrayList<>();
      CbbgConfig config = CbbgConfig.load(file, (message, cause) -> warnings.add(cause));
      if (!warnings.isEmpty()) {
        Throwable cause = warnings.get(0);
        if (cause instanceof NullPointerException || cause instanceof IndexOutOfBoundsException) {
          throw new AssertionError("Unexpected parser failure", cause);
        }
        if (warnings.size() != 1 || !config.equals(new CbbgConfig(CbbgConfig.Mode.ENABLED))) {
          throw new AssertionError("Failed to recover with defaults", cause);
        }
      }
      checkNormalized(config);

      CbbgConfig.save(file, config, CbbgConfigFuzzer::fail);
      if (!config.equals(CbbgConfig.load(file, CbbgConfigFuzzer::fail))) {
        throw new AssertionError("Settings changed after save and reload");
      }
    } finally {
      Files.deleteIfExists(file);
    }
  }

  private static void checkNormalized(CbbgConfig config) {
    if (config.pixelFormat() != CbbgConfig.PixelFormat.RGBA16F
        || config.stbnSize() < 16
        || config.stbnSize() > 256
        || config.stbnDepth() < 8
        || config.stbnDepth() > 128
        || !Float.isFinite(config.strength())
        || config.strength() < 0.5f
        || config.strength() > 4.0f) {
      throw new AssertionError("Invalid normalized settings");
    }
  }

  private static void fail(String message, Throwable cause) {
    throw new AssertionError(message, cause);
  }
}
