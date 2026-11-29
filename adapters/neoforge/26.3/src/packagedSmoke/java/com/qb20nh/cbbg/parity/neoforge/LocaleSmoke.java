package com.qb20nh.cbbg.parity.neoforge;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.locale.Language;
import org.jspecify.annotations.NullMarked;
import org.slf4j.Logger;

/** Checks the installed resource manager and actual NeoForge settings entry for each locale. */
@NullMarked
final class LocaleSmoke {
    private static final Logger LOGGER = LogUtils.getLogger();
    private final String original;
    private final Iterator<Map.Entry<String, Map<String, String>>> locales;
    private final Supplier<Screen> settings;
    private String locale;
    private Map<String, String> translations = Map.of();
    private CompletableFuture<Void> reload;

    LocaleSmoke(Minecraft client, Supplier<Screen> settings) {
        this.settings = settings;
        original = client.getLanguageManager().getSelected();
        locales = discover(client).entrySet().iterator();
        locale = original;
        reload = next(client);
    }

    boolean advance(Minecraft client) {
        if (!reload.isDone() || client.gui.overlay() != null) {
            return false;
        }
        reload.join();
        if (!client.getLanguageManager().getSelected().equals(locale)) {
            throw new AssertionError("The selected Minecraft locale did not change to " + locale);
        }
        if (translations.isEmpty()) {
            LOGGER.info("CBBG_SMOKE_LOCALES_RESTORED_OK locale={}", locale);
            return true;
        }
        verifyTranslations();
        client.gui.setScreen(settings.get());
        var title = Objects.requireNonNull(client.gui.screen()).getTitle().getString();
        if (!title.equals(translations.get("cbbg.config.title"))) {
            throw new AssertionError("The CBBG settings title did not use " + locale);
        }
        LOGGER.info("CBBG_SMOKE_LOCALE_OK locale={} keys={}", locale, translations.size());
        reload = next(client);
        return false;
    }

    private void verifyTranslations() {
        translations.forEach((key, value) -> {
            if (!value.equals(Language.getInstance().getOrDefault(key))) {
                throw new AssertionError("Incorrect runtime translation for " + locale + "/" + key);
            }
        });
    }

    private CompletableFuture<Void> next(Minecraft client) {
        if (locales.hasNext()) {
            var entry = locales.next();
            locale = entry.getKey();
            translations = entry.getValue();
        } else {
            locale = original;
            translations = Map.of();
        }
        client.getLanguageManager().setSelected(locale);
        return client.reloadResourcePacks();
    }

    private static Map<String, Map<String, String>> discover(Minecraft client) {
        Map<String, Map<String, String>> result = new TreeMap<>();
        client.getResourceManager().listResources(
                "lang", id -> id.getNamespace().equals("cbbg") && id.getPath().endsWith(".json"))
                .forEach((id, resource) -> {
                    String code = id.getPath().substring("lang/".length(), id.getPath().length() - ".json".length());
                    Map<String, String> expected = new TreeMap<>();
                    try (var stream = resource.open()) {
                        Language.loadFromJson(stream, expected::put);
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                    if (expected.isEmpty() || client.getLanguageManager().getLanguage(code) == null) {
                        throw new AssertionError("Unavailable packaged locale " + code);
                    }
                    result.put(code, expected);
                });
        var english = Objects.requireNonNull(result.get("en_us"));
        if (result.size() < 2 || result.values().stream().anyMatch(values -> !values.keySet().equals(english.keySet()))) {
            throw new AssertionError("Packaged language keys do not match English");
        }
        return result;
    }
}
