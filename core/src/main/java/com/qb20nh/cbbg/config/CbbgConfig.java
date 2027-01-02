// Temporary CI routing check for issue 249.
package com.qb20nh.cbbg.config;

import com.qb20nh.cbbg.internal.gson.stream.JsonReader;
import com.qb20nh.cbbg.internal.gson.stream.JsonToken;
import com.qb20nh.cbbg.internal.gson.stream.JsonWriter;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.BiConsumer;
import org.jspecify.annotations.Nullable;

public final class CbbgConfig {
  private final Mode mode;
  private final PixelFormat pixelFormat;
  private final int stbnSize;
  private final int stbnDepth;
  private final long stbnSeed;
  private final float strength;
  private final Toggles toggles;

  // Setters publish a new snapshot via the volatile instance. Readers never mutate a snapshot.
  private static final class Toggles {
    final boolean notifyChat;
    final boolean notifyToast;
    final boolean preloadPipelines;

    Toggles(boolean notifyChat, boolean notifyToast, boolean preloadPipelines) {
      this.notifyChat = notifyChat;
      this.notifyToast = notifyToast;
      this.preloadPipelines = preloadPipelines;
    }
  }

  public enum Mode {
    ENABLED("enabled"),
    DISABLED("disabled"),
    /** Split-screen demo: left = enabled (dither), right = disabled (no dither). */
    DEMO("demo");

    private final String name;

    Mode(String name) {
      this.name = name;
    }

    public boolean isActive() {
      return this != DISABLED;
    }

    public String getSerializedName() {
      return this.name;
    }
  }

  public enum PixelFormat {
    RGBA8("rgba8"),
    RGBA16F("rgba16f"),
    /**
     * @deprecated Use {@link #RGBA16F}; retained for binary compatibility. Requests are ignored.
     */
    @Deprecated
    RGBA32F("rgba32f");

    private final String name;

    PixelFormat(String name) {
      this.name = name;
    }

    public String getSerializedName() {
      return this.name;
    }
  }

  private static @Nullable Path path;
  private static @Nullable BiConsumer<String, Throwable> warning;

  private static volatile @Nullable CbbgConfig instance;

  /** Called by the loader before any renderer or settings UI accesses the singleton. */
  public static synchronized void configure(Path configFile, BiConsumer<String, Throwable> logger) {
    Path normalized = Objects.requireNonNull(configFile, "configFile").toAbsolutePath().normalize();
    Objects.requireNonNull(logger, "logger");
    // skipcq: JAVA-W1060
    if (path != null && !path.equals(normalized)) {
      // skipcq: JAVA-W1060
      throw new IllegalStateException("CBBG configuration already initialized at " + path);
    }
    path = normalized;
    warning = logger;
  }

  public static CbbgConfig get() {
    // skipcq: JAVA-W1060
    CbbgConfig cfg = instance;
    if (cfg != null) {
      return cfg;
    }
    synchronized (CbbgConfig.class) {
      // skipcq: JAVA-W1060
      cfg = instance;
      if (cfg != null) {
        return cfg;
      }
      if (path == null) {
        throw new IllegalStateException("The loader must configure CBBG before accessing settings");
      }
      cfg = load(path, Objects.requireNonNull(warning));
      instance = cfg;
      return cfg;
    }
  }

  public static synchronized void setMode(@Nullable Mode mode) {
    if (mode == null) {
      return;
    }
    CbbgConfig current = get();
    CbbgConfig next =
        new CbbgConfig(
            mode,
            current.pixelFormat,
            current.stbnSize,
            current.stbnDepth,
            current.stbnSeed,
            current.strength,
            current.toggles);
    instance = next;
    save(next);
  }

  private static void logDeprecatedFormat() {
    java.util.logging.Logger.getLogger("cbbg")
        .warning("Ignoring deprecated RGBA32F request. CBBG uses RGBA16F.");
  }

  public static synchronized void setPixelFormat(@Nullable PixelFormat format) {
    if (format == PixelFormat.RGBA32F) {
      logDeprecatedFormat();
      return;
    }
    if (format == null) {
      return;
    }
    CbbgConfig current = get();
    CbbgConfig next =
        new CbbgConfig(
            current.mode,
            format,
            current.stbnSize,
            current.stbnDepth,
            current.stbnSeed,
            current.strength,
            current.toggles);
    instance = next;
    save(next);
  }

  public static synchronized void setStbnSize(int size) {
    CbbgConfig current = get();
    CbbgConfig next =
        new CbbgConfig(
            current.mode,
            current.pixelFormat,
            size,
            current.stbnDepth,
            current.stbnSeed,
            current.strength,
            current.toggles);
    instance = next;
    save(next);
  }

  public static synchronized void setStbnDepth(int depth) {
    CbbgConfig current = get();
    CbbgConfig next =
        new CbbgConfig(
            current.mode,
            current.pixelFormat,
            current.stbnSize,
            depth,
            current.stbnSeed,
            current.strength,
            current.toggles);
    instance = next;
    save(next);
  }

  public static synchronized void setStbnSeed(long seed) {
    CbbgConfig current = get();
    CbbgConfig next =
        new CbbgConfig(
            current.mode,
            current.pixelFormat,
            current.stbnSize,
            current.stbnDepth,
            seed,
            current.strength,
            current.toggles);
    instance = next;
    save(next);
  }

  public static synchronized void setStrength(float strength) {
    CbbgConfig current = get();
    CbbgConfig next =
        new CbbgConfig(
            current.mode,
            current.pixelFormat,
            current.stbnSize,
            current.stbnDepth,
            current.stbnSeed,
            strength,
            current.toggles);
    instance = next;
    save(next);
  }

  public static synchronized void setNotifyChat(boolean notify) {
    CbbgConfig current = get();
    saveToggles(current, new Toggles(notify, current.notifyToast(), current.preloadPipelines()));
  }

  public static synchronized void setNotifyToast(boolean notify) {
    CbbgConfig current = get();
    saveToggles(current, new Toggles(current.notifyChat(), notify, current.preloadPipelines()));
  }

  public static synchronized void setPreloadPipelines(boolean enabled) {
    CbbgConfig current = get();
    if (enabled == current.preloadPipelines()) return;
    saveToggles(current, new Toggles(current.notifyChat(), current.notifyToast(), enabled));
  }

  private static void saveToggles(CbbgConfig current, Toggles updated) {
    CbbgConfig next =
        new CbbgConfig(
            current.mode,
            current.pixelFormat,
            current.stbnSize,
            current.stbnDepth,
            current.stbnSeed,
            current.strength,
            updated);
    instance = next;
    save(next);
  }

  public CbbgConfig(
      @Nullable Mode mode,
      @Nullable PixelFormat pixelFormat,
      int stbnSize,
      int stbnDepth,
      long stbnSeed,
      float strength,
      boolean notifyChat,
      boolean notifyToast) {
    this(
        mode,
        pixelFormat,
        stbnSize,
        stbnDepth,
        stbnSeed,
        strength,
        new Toggles(notifyChat, notifyToast, false));
  }

  private CbbgConfig(
      @Nullable Mode mode,
      @Nullable PixelFormat pixelFormat,
      int stbnSize,
      int stbnDepth,
      long stbnSeed,
      float strength,
      Toggles toggles) {
    this.mode = mode == null ? Mode.ENABLED : mode;
    // Keep the constructor signature for integrations and normalize legacy saved formats.
    if (pixelFormat == PixelFormat.RGBA32F) logDeprecatedFormat();
    this.pixelFormat = PixelFormat.RGBA16F;
    this.stbnSize = Integer.highestOneBit(Math.max(16, Math.min(stbnSize, 256)));
    this.stbnDepth = Integer.highestOneBit(Math.max(8, Math.min(stbnDepth, 128)));
    this.stbnSeed = stbnSeed;
    this.strength = clampStrength(strength);
    this.toggles = toggles;
  }

  public CbbgConfig(@Nullable Mode mode) {
    this(mode, PixelFormat.RGBA16F, 128, 64, 0, 1.0f, true, true);
  }

  static CbbgConfig load(Path path, BiConsumer<String, Throwable> warning) {
    if (!Files.isRegularFile(path)) {
      CbbgConfig cfg = new CbbgConfig(Mode.ENABLED);
      save(path, cfg, warning);
      return cfg;
    }

    try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
      return read(reader);
    } catch (ParseFailureException e) {
      warning.accept("Failed to parse " + path + " (resetting to defaults).", e);
      CbbgConfig cfg = new CbbgConfig(Mode.ENABLED);
      save(path, cfg, warning);
      return cfg;
    } catch (Exception e) {
      warning.accept("Failed to read " + path + " (using defaults).", e);
      return new CbbgConfig(Mode.ENABLED);
    }
  }

  private static void save(CbbgConfig cfg) {
    save(Objects.requireNonNull(path), cfg, Objects.requireNonNull(warning));
  }

  static void save(Path path, CbbgConfig cfg, BiConsumer<String, Throwable> warning) {
    try {
      if (Files.isSymbolicLink(path) && !Files.isRegularFile(path)) {
        throw new IOException("Configuration link does not resolve to a regular file");
      }
      Path directory = Objects.requireNonNull(path.toAbsolutePath().getParent());
      if (!Files.isDirectory(directory)) Files.createDirectories(directory);
      try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
        JsonWriter json = new JsonWriter(writer);
        json.setIndent("  ");
        json.setHtmlSafe(true);
        json.beginObject();
        json.name("mode").value(cfg.mode().name());
        json.name("pixelFormat").value(cfg.pixelFormat().name());
        json.name("stbnSize").value(cfg.stbnSize());
        json.name("stbnDepth").value(cfg.stbnDepth());
        json.name("stbnSeed").value(cfg.stbnSeed());
        json.name("strength").value(Float.valueOf(cfg.strength()));
        json.name("notifyChat").value(cfg.notifyChat());
        json.name("notifyToast").value(cfg.notifyToast());
        // Keep existing files byte-compatible when the optional setting is off.
        if (cfg.preloadPipelines()) json.name("preloadPipelines").value(true);
        json.endObject();
      }
    } catch (Exception e) {
      warning.accept("Failed to write " + path + ".", e);
    }
  }

  private static float clampStrength(float strength) {
    if (Float.isNaN(strength) || Float.isInfinite(strength)) {
      return 1.0f;
    }
    return Math.min(4.0f, Math.max(0.5f, strength));
  }

  private static CbbgConfig read(BufferedReader input) throws IOException {
    JsonReader json = new JsonReader(input);
    json.setLenient(true);
    try {
      requireDocument(json);

      Mode mode = null;
      PixelFormat pixelFormat = null;
      int stbnSize = 128;
      int stbnDepth = 64;
      long stbnSeed = 0;
      float strength = 1.0f;
      boolean notifyChat = true;
      boolean notifyToast = true;
      boolean preloadPipelines = false;

      json.beginObject();
      while (json.hasNext()) {
        switch (json.nextName()) {
          case "mode":
            mode = modeValue(readNullableString(json));
            break;
          case "pixelFormat":
            pixelFormat = pixelFormatValue(readNullableString(json));
            break;
          case "stbnSize":
            stbnSize = readInt(json, stbnSize);
            break;
          case "stbnDepth":
            stbnDepth = readInt(json, stbnDepth);
            break;
          case "stbnSeed":
            stbnSeed = readLong(json, stbnSeed);
            break;
          case "strength":
            strength = readStrength(json);
            break;
          case "notifyChat":
            notifyChat = readBoolean(json, notifyChat);
            break;
          case "preloadPipelines":
            preloadPipelines = readBoolean(json, preloadPipelines);
            break;
          case "notifyToast":
            notifyToast = readBoolean(json, notifyToast);
            break;
          default:
            json.skipValue();
        }
      }
      json.endObject();
      // Gson checks for trailing content with lenient mode restored to false.
      json.setLenient(false);
      if (json.peek() != JsonToken.END_DOCUMENT) {
        throw new TrailingContentException();
      }
      return new CbbgConfig(
          mode,
          pixelFormat,
          stbnSize,
          stbnDepth,
          stbnSeed,
          strength,
          new Toggles(notifyChat, notifyToast, preloadPipelines));
    } catch (EmptyDocumentException | TrailingContentException e) {
      throw e;
    } catch (IOException | IllegalStateException e) {
      throw new ParseFailureException(e);
    }
  }

  // Empty input and JSON null are read failures. Preserve the file instead of resetting it.
  private static void requireDocument(JsonReader json) throws IOException {
    try {
      if (consumeNull(json)) throw new EmptyDocumentException(null);
    } catch (EOFException e) {
      throw new EmptyDocumentException(e);
    }
  }

  private static boolean consumeNull(JsonReader json) throws IOException {
    if (json.peek() != JsonToken.NULL) {
      return false;
    }
    json.nextNull();
    return true;
  }

  private static @Nullable String readNullableString(JsonReader json) throws IOException {
    return consumeNull(json) ? null : json.nextString();
  }

  private static float readStrength(JsonReader json) throws IOException {
    return consumeNull(json) ? 1.0f : (float) json.nextDouble();
  }

  private static int readInt(JsonReader json, int previous) throws IOException {
    try {
      return consumeNull(json) ? previous : json.nextInt();
    } catch (NumberFormatException e) {
      throw new ParseFailureException(e);
    }
  }

  private static long readLong(JsonReader json, long previous) throws IOException {
    try {
      return consumeNull(json) ? previous : json.nextLong();
    } catch (NumberFormatException e) {
      throw new ParseFailureException(e);
    }
  }

  private static boolean readBoolean(JsonReader json, boolean previous) throws IOException {
    if (consumeNull(json)) {
      return previous;
    }
    if (json.peek() == JsonToken.STRING) {
      return Boolean.parseBoolean(json.nextString());
    }
    return json.nextBoolean();
  }

  private static @Nullable Mode modeValue(@Nullable String name) {
    for (Mode value : Mode.values()) {
      if (value.name().equals(name)) return value;
    }
    return null;
  }

  private static @Nullable PixelFormat pixelFormatValue(@Nullable String name) {
    for (PixelFormat value : PixelFormat.values()) {
      if (value.name().equals(name)) return value;
    }
    return null;
  }

  private static final class ParseFailureException extends RuntimeException {
    ParseFailureException(Throwable cause) {
      super(cause);
    }
  }

  private static final class EmptyDocumentException extends RuntimeException {
    EmptyDocumentException(@Nullable Throwable cause) {
      super(cause);
    }
  }

  private static final class TrailingContentException extends RuntimeException {}

  public Mode mode() {
    return mode;
  }

  public PixelFormat pixelFormat() {
    return pixelFormat;
  }

  public int stbnSize() {
    return stbnSize;
  }

  public int stbnDepth() {
    return stbnDepth;
  }

  public long stbnSeed() {
    return stbnSeed;
  }

  public float strength() {
    return strength;
  }

  public boolean notifyChat() {
    return toggles.notifyChat;
  }

  public boolean preloadPipelines() {
    return toggles.preloadPipelines;
  }

  public boolean notifyToast() {
    return toggles.notifyToast;
  }

  @Override
  public boolean equals(@Nullable Object other) {
    if (this == other) return true;
    if (!(other instanceof CbbgConfig)) return false;
    CbbgConfig that = (CbbgConfig) other;
    return mode == that.mode
        && pixelFormat == that.pixelFormat
        && stbnSize == that.stbnSize
        && stbnDepth == that.stbnDepth
        && stbnSeed == that.stbnSeed
        && Float.compare(strength, that.strength) == 0
        && notifyChat() == that.notifyChat()
        && notifyToast() == that.notifyToast()
        && preloadPipelines() == that.preloadPipelines();
  }

  @Override
  public int hashCode() {
    int result = mode.hashCode();
    result = 31 * result + pixelFormat.hashCode();
    result = 31 * result + stbnSize;
    result = 31 * result + stbnDepth;
    result = 31 * result + Long.hashCode(stbnSeed);
    result = 31 * result + Float.hashCode(strength);
    result = 31 * result + Boolean.hashCode(notifyChat());
    result = 31 * result + Boolean.hashCode(notifyToast());
    return 31 * result + Boolean.hashCode(preloadPipelines());
  }

  @Override
  public String toString() {
    return "CbbgConfig[mode="
        + mode
        + ", pixelFormat="
        + pixelFormat
        + ", stbnSize="
        + stbnSize
        + ", stbnDepth="
        + stbnDepth
        + ", stbnSeed="
        + stbnSeed
        + ", strength="
        + strength
        + ", notifyChat="
        + notifyChat()
        + ", notifyToast="
        + notifyToast()
        + ", preloadPipelines="
        + preloadPipelines()
        + "]";
  }
}
