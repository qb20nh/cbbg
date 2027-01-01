package com.qb20nh.cbbg.config;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@NullMarked
class CbbgConfigPersistenceTest {
  @TempDir Path directory;

  @Test
  void sharedConfigurationDirectoryKeepsItsSettings() throws Exception {
    Path shared = Files.createDirectory(directory.resolve("shared"));
    Path linked = Files.createSymbolicLink(directory.resolve("config"), shared);
    CbbgConfig config = new CbbgConfig(CbbgConfig.Mode.DEMO);
    CbbgConfig.save(linked.resolve("cbbg.json"), config, (message, error) -> fail(message));
    assertEquals(
        config, CbbgConfig.load(shared.resolve("cbbg.json"), (message, error) -> fail(message)));
  }

  @Test
  void missingLinkedConfigDoesNotCreateAnExternalFile() throws Exception {
    Path target = directory.resolve("missing.json");
    Path link = Files.createSymbolicLink(directory.resolve("cbbg.json"), target);
    List<String> warnings = new ArrayList<>();
    CbbgConfig.load(link, (message, error) -> warnings.add(message));
    assertFalse(warnings.isEmpty());
    assertFalse(Files.exists(target));
    assertTrue(Files.isSymbolicLink(link));
  }

  @Test
  void invalidNoiseDimensionsRoundDownWithoutResettingOtherSettings() throws Exception {
    Path path = directory.resolve("cbbg.json");
    String json = "{\"mode\":\"DEMO\",\"stbnSize\":127,\"stbnDepth\":9,\"stbnSeed\":42}";
    Files.write(path, json.getBytes(StandardCharsets.UTF_8));
    CbbgConfig loaded = CbbgConfig.load(path, (message, error) -> fail(message));
    assertEquals(64, loaded.stbnSize());
    assertEquals(8, loaded.stbnDepth());
    assertEquals(42L, loaded.stbnSeed());
    assertEquals(CbbgConfig.Mode.DEMO, loaded.mode());
    CbbgConfig.save(path, loaded, (message, error) -> fail(message));
    assertEquals(loaded, CbbgConfig.load(path, (message, error) -> fail(message)));
  }

  @Test
  void supportedNoiseDimensionsRemainUnchanged() {
    for (int size = 16; size <= 256; size *= 2) {
      for (int depth = 8; depth <= 128; depth *= 2) {
        CbbgConfig config = new CbbgConfig(null, null, size, depth, 0L, 1.0f, true, true);
        assertEquals(size, config.stbnSize());
        assertEquals(depth, config.stbnDepth());
      }
    }
  }

  @Test
  void missingFileWritesDefaultsAtInjectedPath() throws Exception {
    Path path = directory.resolve("config/cbbg.json");
    List<String> warnings = new ArrayList<>();
    CbbgConfig config = CbbgConfig.load(path, (message, error) -> warnings.add(message));
    assertEquals(new CbbgConfig(CbbgConfig.Mode.ENABLED), config);
    assertTrue(Files.isRegularFile(path));
    assertTrue(warnings.isEmpty());
    assertEquals(config, CbbgConfig.load(path, (message, error) -> fail(message)));
  }

  @Test
  void allSettingsRoundTripUsingExistingDiskNames() throws Exception {
    Path path = directory.resolve("cbbg.json");
    CbbgConfig config =
        new CbbgConfig(
            CbbgConfig.Mode.DEMO,
            CbbgConfig.PixelFormat.RGBA32F,
            64,
            32,
            Long.MIN_VALUE,
            2.5f,
            false,
            false);
    CbbgConfig.save(path, config, (message, error) -> fail(message));
    CbbgConfig loaded = CbbgConfig.load(path, (message, error) -> fail(message));
    assertEquals(config, loaded);
    assertEquals(config.hashCode(), loaded.hashCode());
    String json = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    assertTrue(json.contains("\"mode\": \"DEMO\""));
    assertTrue(json.contains("\"pixelFormat\": \"RGBA16F\""));
    assertTrue(json.contains("\"stbnSeed\": -9223372036854775808"));
  }

  @Test
  void legacyPrecisionLoadsAsHalfWithoutRewritingOtherSettings() throws Exception {
    String old = "{\"pixelFormat\":\"RGBA32F\",\"mode\":\"DEMO\",\"stbnSeed\":42}";
    Path path = write(old);
    CbbgConfig config = CbbgConfig.load(path, (message, error) -> fail(message));
    assertEquals(CbbgConfig.PixelFormat.RGBA16F, config.pixelFormat());
    assertEquals(CbbgConfig.Mode.DEMO, config.mode());
    assertEquals(42, config.stbnSeed());
    assertEquals(old, new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
  }

  @Test
  void preloadOptionPreservesIndependentNotificationSettings() throws Exception {
    Path path = write("{\"notifyChat\":false,\"preloadPipelines\":true,\"notifyToast\":true}");
    CbbgConfig config = CbbgConfig.load(path, (message, error) -> fail(message));
    assertTrue(config.preloadPipelines());
    assertFalse(config.notifyChat());
    assertTrue(config.notifyToast());
    CbbgConfig.save(path, config, (message, error) -> fail(message));
    assertEquals(config, CbbgConfig.load(path, (message, error) -> fail(message)));
  }

  @Test
  void emptyConfigKeepsTheOriginalFile() throws Exception {
    String input = "  \n";
    Path path = write(input);
    List<String> warnings = new ArrayList<>();
    CbbgConfig config = CbbgConfig.load(path, (message, error) -> warnings.add(message));
    assertFalse(config.preloadPipelines());
    assertEquals(1, warnings.size());
    assertEquals(input, new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
  }

  @Test
  void oldPartialConfigKeepsNewFieldDefaults() throws Exception {
    Path path = write("{\"mode\":\"DISABLED\"}");
    assertEquals(
        new CbbgConfig(CbbgConfig.Mode.DISABLED),
        CbbgConfig.load(path, (message, error) -> fail(message)));
  }

  @Test
  void malformedConfigIsResetButNullDocumentUsesDefaultsWithoutRewriting() throws Exception {
    List<String> warnings = new ArrayList<>();
    Path path = write("{ invalid json");
    assertEquals(
        new CbbgConfig(CbbgConfig.Mode.ENABLED),
        CbbgConfig.load(path, (message, error) -> warnings.add(message)));
    assertEquals(1, warnings.size());
    assertEquals(
        new CbbgConfig(CbbgConfig.Mode.ENABLED),
        CbbgConfig.load(path, (message, error) -> fail(message)));
    Files.write(path, "null".getBytes(StandardCharsets.UTF_8));
    CbbgConfig.load(path, (message, error) -> warnings.add(message));
    assertEquals("null", new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
    assertEquals(2, warnings.size());
  }

  @Test
  void writeFailureReportsWarningAndDoesNotThrow() {
    List<String> warnings = new ArrayList<>();
    CbbgConfig.save(
        directory,
        new CbbgConfig(CbbgConfig.Mode.ENABLED),
        (message, error) -> warnings.add(message));
    assertEquals(1, warnings.size());
  }

  private Path write(String json) throws Exception {
    Path path = directory.resolve("cbbg.json");
    Files.write(path, json.getBytes(StandardCharsets.UTF_8));
    return path;
  }
}
