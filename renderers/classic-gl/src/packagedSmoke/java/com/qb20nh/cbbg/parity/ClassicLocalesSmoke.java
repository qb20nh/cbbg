package com.qb20nh.cbbg.parity;

import java.io.IOException;
import java.util.Iterator;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.locale.Language;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/** Reloads each packaged locale and exercises its actual settings screen. */
@NullMarked
final class ClassicLocalesSmoke {
  @FunctionalInterface
  interface SettingsFactory {
    Screen open(Minecraft client) throws ReflectiveOperationException;
  }

  private final String originalLocale;
  private final SettingsFactory factory;
  private final LongSupplier presentations;
  private final @Nullable Screen parent;
  private final Map<String, Map<String, String>> locales = new TreeMap<>();
  private final Iterator<Entry<String, Map<String, String>>> remaining;
  private @Nullable Entry<String, Map<String, String>> current;
  private @Nullable CompletableFuture<Void> reload;
  private int ticksSinceReload;
  private @Nullable Screen settings;
  private long openedAt;

  ClassicLocalesSmoke(
      Minecraft client,
      SettingsFactory factory,
      LongSupplier presentations,
      @Nullable Screen parent)
      throws Exception {
    this.factory = factory;
    this.presentations = presentations;
    this.parent = parent;
    originalLocale = client.getLanguageManager().getSelected();
    var resources =
        client
            .getResourceManager()
            .listResources(
                "lang", id -> id.getNamespace().equals("cbbg") && id.getPath().endsWith(".json"));
    for (var entry : resources.entrySet()) {
      String path = entry.getKey().getPath();
      String locale = path.substring(5, path.length() - 5);
      Map<String, String> translations = new TreeMap<>();
      try (var stream = entry.getValue().open()) {
        Language.loadFromJson(stream, translations::put);
      }
      if (translations.isEmpty() || client.getLanguageManager().getLanguage(locale) == null) {
        throw new AssertionError("Empty or unavailable packaged CBBG locale: " + locale);
      }
      locales.put(locale, translations);
    }
    if (locales.size() < 2 || !locales.containsKey("en_us")) {
      throw new AssertionError("Missing packaged CBBG locales");
    }
    var englishKeys = Objects.requireNonNull(locales.get("en_us")).keySet();
    for (var entry : locales.entrySet()) {
      if (!entry.getValue().keySet().equals(englishKeys)) {
        throw new AssertionError("Translation keys differ from en_us: " + entry.getKey());
      }
    }
    remaining = locales.entrySet().iterator();
    next(client);
  }

  boolean tick(Minecraft client) throws IOException, ReflectiveOperationException {
    if (++ticksSinceReload > 1200) {
      throw new AssertionError(
          "Timed out checking locale " + client.getLanguageManager().getSelected());
    }
    var pending = reload;
    if (client.getOverlay() != null || (pending != null && !pending.isDone())) return false;
    if (pending != null) {
      pending.join();
      reload = null;
    }
    var language = current;
    if (language == null) {
      if (!originalLocale.equals(client.getLanguageManager().getSelected())
          || client.screen != null) {
        throw new AssertionError("Previous language or world screen was not restored");
      }
      System.out.println(
          "CBBG_CLASSIC_LOCALES_PASS restored=" + originalLocale + " count=" + locales.size());
      return true;
    }
    String locale = language.getKey();
    Screen screen = settings;
    if (screen == null) {
      requireTranslations(client, locale, language.getValue());
      screen = factory.open(client);
      if (!ClassicSettingsControls.titleIs(screen, "cbbg.config.title")) {
        throw new AssertionError("Incorrect localized settings title: " + locale);
      }
      settings = screen;
      openedAt = presentations.getAsLong();
      return false;
    }
    if (presentations.getAsLong() <= openedAt) return false;
    requireScreen(client, screen);
    captureSettings(client, locale);
    ClassicSettingsControls.click(screen, "cbbg.config.button.done");
    requireScreen(client, parent);
    if (parent != null) parent.onClose();
    requireScreen(client, null);
    System.out.println(
        "CBBG_CLASSIC_LOCALE code=" + locale + " keys=" + language.getValue().size());
    settings = null;
    next(client);
    return false;
  }

  private static void captureSettings(Minecraft client, String locale) throws IOException {
    try (var image = Screenshot.takeScreenshot(client.getMainRenderTarget())) {
      if (image.getWidth() != client.getWindow().getWidth()
          || image.getHeight() != client.getWindow().getHeight()) {
        throw new AssertionError("Localized settings screenshot does not match the window");
      }
      image.writeToFile(client.gameDirectory.toPath().resolve("locale-" + locale + ".png"));
    }
  }

  private static void requireTranslations(
      Minecraft client, String locale, Map<String, String> translations) {
    if (!locale.equals(client.getLanguageManager().getSelected())) {
      throw new AssertionError("Minecraft did not select " + locale);
    }
    for (var entry : translations.entrySet()) {
      if (!entry.getValue().equals(Language.getInstance().getOrDefault(entry.getKey()))) {
        throw new AssertionError("Incorrect active translation: " + locale + "/" + entry.getKey());
      }
    }
  }

  private void next(Minecraft client) {
    var language = remaining.hasNext() ? remaining.next() : null;
    current = language;
    String requested = language == null ? originalLocale : language.getKey();
    ticksSinceReload = 0;
    if (client.getLanguageManager().getSelected().equals(requested)) {
      reload = null;
    } else {
      client.getLanguageManager().setSelected(requested);
      reload = client.reloadResourcePacks();
    }
  }

  @SuppressWarnings(
      "ReferenceEquality") // The native settings screen must restore its actual parent.
  private static void requireScreen(Minecraft client, @Nullable Screen screen) {
    if (client.screen != screen) throw new AssertionError("Unexpected screen during locale test");
  }
}
