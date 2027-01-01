package com.qb20nh.cbbg.render.stbn;

import static org.junit.jupiter.api.Assertions.*;

import com.qb20nh.cbbg.api.NoiseVolume;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@NullMarked
class NoiseCacheTest {
  @TempDir Path directory;

  @Test
  void cleanupOnlyRemovesGeneratedNonDefaultEntries() throws Exception {
    createCache();
    Path nested = Files.createDirectory(directory.resolve("other")).resolve("stbn_16x16x8_0.png");
    Path note = directory.resolve("stbn_notes.png");
    Path defaults = directory.resolve("stbn_128x128x64_1.png");
    for (Path file : new Path[] {nested, note, defaults}) Files.write(file, new byte[] {7});
    NoiseCache.clearExceptDefaults(directory);
    assertFalse(Files.exists(directory.resolve("stbn_16x16x8_0.png")));
    assertFalse(Files.exists(directory.resolve("stbn_16x16x8.sha256")));
    for (Path file : new Path[] {nested, note, defaults})
      assertArrayEquals(new byte[] {7}, Files.readAllBytes(file));
  }

  @Test
  void sharedDirectoryAcceptsFramesButRejectsLinkedEntries() throws Exception {
    Path shared = Files.createDirectory(directory.resolve("shared"));
    Path link = Files.createSymbolicLink(directory.resolve("cache"), shared);
    NoiseCache.saveFrames(
        link, 16, 16, 8, 42L, (frame, file) -> Files.write(file, new byte[] {(byte) frame}));
    assertTrue(
        new NoiseCache(shared, (message, error) -> fail(message)).isCacheValid(16, 16, 8, 42L));
    Path manifest = shared.resolve("stbn_16x16x8.sha256");
    Path original = Files.move(manifest, directory.resolve("original"));
    Files.createSymbolicLink(manifest, original);
    assertTrue(NoiseCache.readHashes(link, 16, 16, 8, 42L).isEmpty());
  }

  @Test
  void failedRegenerationPreservesPreviousEntry() throws Exception {
    Path file = directory.resolve("stbn_16x16x8_0.png");
    NoiseCache.writeEntry(file, path -> Files.write(path, new byte[] {1}));
    assertThrows(
        IOException.class,
        () ->
            NoiseCache.writeEntry(
                file,
                path -> {
                  Files.write(path, new byte[] {2});
                  throw new IOException("Interrupted write");
                }));
    assertArrayEquals(new byte[] {1}, Files.readAllBytes(file));
    try (java.util.stream.Stream<Path> entries = Files.list(directory)) {
      assertEquals(1, entries.count());
    }
  }

  @Test
  void linkedEntriesCannotSupplyCachedFrames() throws Exception {
    createCache();
    Path image = directory.resolve("stbn_16x16x8_0.png");
    Path original = Files.move(image, directory.resolve("original.png"));
    Files.createSymbolicLink(image, original);
    assertFalse(cache().isCacheValid(16, 16, 8));
    assertThrows(IOException.class, () -> NoiseCache.writeEntry(image, path -> fail()));
    NoiseCache.clearExceptDefaults(directory);
    assertTrue(Files.isSymbolicLink(image));
    Files.delete(image);
    createCache();
    assertTrue(cache().isCacheValid(16, 16, 8));
    assertArrayEquals(Files.readAllBytes(image), Files.readAllBytes(original));
  }

  @Test
  void sha256MatchesKnownVector() throws Exception {
    assertEquals(
        "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
        NoiseCache.calculateSHA256("abc".getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void existingCacheLayoutRemainsValidWithoutRewriting() throws Exception {
    NoiseCache cache = cache();
    assertFalse(cache.isCacheValid(16, 16, 8));
    byte[] manifest = createCache();
    assertTrue(cache.isCacheValid(16, 16, 8));
    assertArrayEquals(manifest, Files.readAllBytes(directory.resolve("stbn_16x16x8.sha256")));
    assertFalse(cache.isCacheValid(32, 16, 8));
    assertFalse(
        new NoiseCache(directory.resolve("other"), (message, error) -> fail(message))
            .isCacheValid(16, 16, 8));
  }

  @Test
  void cacheWithoutAlgorithmIdentityRegenerates() throws Exception {
    createCache("# seed 0\n");
    assertFalse(cache().isCacheValid(16, 16, 8, 0L));
  }

  @Test
  void unknownAndDuplicateAlgorithmMetadataCannotReuseFrames() throws Exception {
    for (String header :
        new String[] {
          "# seed 0\n# algorithm invalid\n",
          "# seed 0\n# algorithm 1\n",
          NoiseCache.seedHeader(0) + "# algorithm " + NoiseVolume.algorithmVersion() + "\n"
        }) {
      createCache(header);
      assertFalse(cache().isCacheValid(16, 16, 8, 0L));
    }
  }

  @Test
  void changedAndMissingSlicesInvalidateCache() throws Exception {
    createCache();
    Files.write(directory.resolve("stbn_16x16x8_3.png"), new byte[] {99});
    assertFalse(cache().isCacheValid(16, 16, 8));
    createCache();
    Files.delete(directory.resolve("stbn_16x16x8_7.png"));
    assertFalse(cache().isCacheValid(16, 16, 8));
  }

  @Test
  void truncatedManifestAndReadFailureInvalidateCache() throws Exception {
    createCache();
    Path manifest = directory.resolve("stbn_16x16x8.sha256");
    Files.write(manifest, new byte[0]);
    assertFalse(cache().isCacheValid(16, 16, 8));
    Files.delete(manifest);
    Files.createDirectory(manifest);
    List<String> warnings = new ArrayList<>();
    assertFalse(
        new NoiseCache(directory, (message, error) -> warnings.add(message))
            .isCacheValid(16, 16, 8));
    assertEquals(1, warnings.size());
  }

  private NoiseCache cache() {
    return new NoiseCache(directory, (message, error) -> fail(message));
  }

  @Test
  void seedIsPartOfCacheIdentityAndUnknownLegacySeedIsRegenerated() throws Exception {
    byte[] entries = createCache("");
    assertFalse(cache().isCacheValid(16, 16, 8));
    assertFalse(cache().isCacheValid(16, 16, 8, 0L));
    assertFalse(cache().isCacheValid(16, 16, 8, 42L));
    String manifest = NoiseCache.seedHeader(42L) + new String(entries, StandardCharsets.UTF_8);
    Files.write(
        directory.resolve("stbn_16x16x8.sha256"), manifest.getBytes(StandardCharsets.UTF_8));
    assertTrue(cache().isCacheValid(16, 16, 8, 42L));
    assertFalse(cache().isCacheValid(16, 16, 8, 0L));
    assertFalse(cache().isCacheValid(16, 16, 8, -42L));
  }

  @Test
  void malformedSeedMetadataCannotReuseFrames() throws Exception {
    byte[] entries = createCache("");
    String manifest =
        NoiseCache.seedHeader(0).replace("# seed 0", "# seed invalid")
            + new String(entries, StandardCharsets.UTF_8);
    Files.write(
        directory.resolve("stbn_16x16x8.sha256"), manifest.getBytes(StandardCharsets.UTF_8));
    assertFalse(cache().isCacheValid(16, 16, 8, 0L));
  }

  private byte[] createCache() throws Exception {
    return createCache(NoiseCache.seedHeader(0));
  }

  private byte[] createCache(String header) throws Exception {
    StringBuilder manifest = new StringBuilder(header);
    for (int z = 0; z < 8; z++) {
      String name = "stbn_16x16x8_" + z + ".png";
      byte[] bytes = {(byte) z, 42};
      Files.write(directory.resolve(name), bytes);
      manifest
          .append(NoiseCache.calculateSHA256(bytes).toUpperCase(Locale.ROOT))
          .append("  ")
          .append(name)
          .append('\n');
    }
    byte[] bytes = manifest.toString().getBytes(StandardCharsets.UTF_8);
    Files.write(directory.resolve("stbn_16x16x8.sha256"), bytes);
    return bytes;
  }
}
