package com.qb20nh.cbbg.render.stbn;

import com.qb20nh.cbbg.api.NoiseVolume;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import org.jspecify.annotations.Nullable;

public final class NoiseCache {
  private final Path directory;
  private final BiConsumer<String, Throwable> warning;
  public static final String HASH_FILE_FMT = "stbn_%dx%dx%d.sha256";
  public static final String IMAGE_BASE_FMT = "stbn_%dx%dx%d_%d";

  public NoiseCache(Path directory, BiConsumer<String, Throwable> warning) {
    this.directory = Objects.requireNonNull(directory, "directory");
    this.warning = Objects.requireNonNull(warning, "warning");
  }

  public boolean isCacheValid(int w, int h, int d) {
    return validateCache(w, h, d, null);
  }

  public boolean isCacheValid(int w, int h, int d, long seed) {
    return validateCache(w, h, d, seed);
  }

  private boolean validateCache(int w, int h, int d, @Nullable Long seed) {
    try {
      Map<String, String> hashes = readHashes(directory, w, h, d, seed);
      if (hashes.isEmpty()) return false;
      for (int z = 0; z < d; z++) {
        String baseName = String.format(IMAGE_BASE_FMT, w, h, d, z);
        String expectedHash = hashes.get(baseName + ".png");

        if (expectedHash == null) {
          return false;
        }

        if (!checkFileHash(w, h, d, z, expectedHash)) {
          return false;
        }
      }
      return true;
    } catch (Exception e) {
      warning.accept("Failed to check STBN cache validity", e);
      return false;
    }
  }

  static Map<String, String> readHashes(Path directory, int w, int h, int d, @Nullable Long seed)
      throws IOException {
    Path hashFile = directory.resolve(String.format(HASH_FILE_FMT, w, h, d));
    if (Files.isSymbolicLink(hashFile) || !Files.exists(hashFile)) {
      return Collections.emptyMap();
    }

    Map<String, String> hashes = new HashMap<>();
    List<String> lines = Files.readAllLines(hashFile);
    if (!matchesAlgorithm(lines)) return Collections.emptyMap();
    if (seed != null && !matchesSeed(lines, seed)) return Collections.emptyMap();
    for (String line : lines) {
      String[] parts = line.trim().split("\\s+", 0);
      if (parts.length >= 2) {
        hashes.put(parts[1], parts[0]);
      }
    }

    return hashes;
  }

  @FunctionalInterface
  interface FrameWriter {
    void write(int frame, Path temporary) throws IOException;
  }

  static void saveFrames(Path directory, int w, int h, int d, long seed, FrameWriter writer)
      throws IOException, NoSuchAlgorithmException {
    if (!Files.isDirectory(directory)) Files.createDirectories(directory);
    StringBuilder manifest = new StringBuilder(seedHeader(seed));
    for (int z = 0; z < d; z++) {
      int frame = z;
      String name = String.format(IMAGE_BASE_FMT, w, h, d, z) + ".png";
      Path file = directory.resolve(name);
      writeEntry(file, path -> writer.write(frame, path));
      manifest
          .append(calculateSHA256(Files.readAllBytes(file)))
          .append("  ")
          .append(name)
          .append(System.lineSeparator());
    }
    Path hashFile = directory.resolve(String.format(HASH_FILE_FMT, w, h, d));
    writeEntry(
        hashFile, path -> Files.write(path, manifest.toString().getBytes(StandardCharsets.UTF_8)));
  }

  @FunctionalInterface
  public interface CacheWriter {
    void write(Path temporary) throws IOException;
  }

  /** Replace a generated entry without truncating an existing file or following a link. */
  public static void writeEntry(Path file, CacheWriter writer) throws IOException {
    if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)
        && !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Not a regular cache file: " + file);
    }
    Path temporary =
        Files.createTempFile(Objects.requireNonNull(file.getParent()), ".stbn-", ".tmp");
    try {
      writer.write(temporary);
      Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  static void clearExceptDefaults(Path directory) throws IOException {
    if (!Files.isDirectory(directory)) return;
    try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory, "stbn_*")) {
      for (Path entry : entries) {
        String name = Objects.requireNonNull(entry.getFileName()).toString();
        if (name.startsWith("stbn_128x128x64_") || name.equals("stbn_128x128x64.sha256")) continue;
        if (name.matches("stbn_([0-9]+)x\\1x[0-9]+(?:_[0-9]+\\.png|\\.sha256)")
            && Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
          Files.deleteIfExists(entry);
        }
      }
    }
  }

  public static String seedHeader(long seed) {
    return "# seed " + seed + "\n# algorithm " + NoiseVolume.algorithmVersion() + "\n";
  }

  private static boolean matchesAlgorithm(List<String> lines) {
    String expected = "# algorithm " + NoiseVolume.algorithmVersion();
    int found = 0;
    for (String line : lines) {
      if (line.startsWith("# algorithm ")) {
        if (!line.equals(expected)) return false;
        found++;
      }
    }
    return found == 1;
  }

  public static boolean matchesSeed(List<String> lines, long seed) {
    for (String line : lines) {
      if (line.startsWith("# seed ")) {
        try {
          return Long.parseLong(line.substring(7).trim()) == seed;
        } catch (NumberFormatException invalid) {
          return false;
        }
      }
    }
    return false;
  }

  private boolean checkFileHash(int w, int h, int d, int z, String expectedHash) {
    try {
      String baseName = String.format(IMAGE_BASE_FMT, w, h, d, z);
      Path imageFile = directory.resolve(baseName + ".png");

      if (!Files.isRegularFile(imageFile, LinkOption.NOFOLLOW_LINKS)) {
        return false;
      }

      byte[] imageBytes = Files.readAllBytes(imageFile);
      String actualHash = calculateSHA256(imageBytes);

      return actualHash.equalsIgnoreCase(expectedHash);
    } catch (Exception e) {
      return false;
    }
  }

  public static String calculateSHA256(byte[] data) throws NoSuchAlgorithmException {
    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    byte[] hash = digest.digest(data);
    StringBuilder hexString = new StringBuilder();
    for (byte b : hash) {
      String hex = Integer.toHexString(0xff & b);
      if (hex.length() == 1) hexString.append('0');
      hexString.append(hex);
    }
    return hexString.toString();
  }
}
