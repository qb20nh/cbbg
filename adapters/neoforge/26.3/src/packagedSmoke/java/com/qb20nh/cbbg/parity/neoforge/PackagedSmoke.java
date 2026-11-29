package com.qb20nh.cbbg.parity.neoforge;

import com.mojang.logging.LogUtils;
import com.mojang.renderpearl.api.GpuFormat;
import com.qb20nh.cbbg.gametest.PackagedReadback;
import com.qb20nh.cbbg.gametest.PackagedTargetAllocation;
import com.qb20nh.cbbg.gametest.ReleaseMapping;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

@NullMarked
@Mod(value = "cbbg_neoforge_parity", dist = Dist.CLIENT)
public final class PackagedSmoke {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String DITHER_CONTROLLER = "com.qb20nh.cbbg.render.DitherController";
    private static final String CONFIG_SCREEN = "com.qb20nh.cbbg.config.gui.CbbgConfigScreen";
    private static final String WORLD_SAVE = "CbbgSmoke";
    private final Class<?> configScreen = releaseClass(CONFIG_SCREEN);
    private final Field presentationCounter = controllerField("long presentations");
    private final Field shownFrame = controllerField("int shownFrame");
    private final boolean restarting = Boolean.getBoolean("cbbg.neoforge.smoke.restart");

    private int stage;
    private int ticks;
    private long renderedFrames;
    private long initialPresentations;
    private @Nullable Screen menu;
    private @Nullable IrisSmoke iris;
    private @Nullable CompletableFuture<Void> reload;
    private @Nullable CompletableFuture<@Nullable Void> readback;
    private @Nullable GenerationSmoke generation;
    private @Nullable WindowSmoke windowSmoke;
    private @Nullable ClientLevel previousLevel;
    private @Nullable ShaderFailureSmoke shaderFailure;
    private @Nullable LocaleSmoke locales;

    public PackagedSmoke() {
        NeoForge.EVENT_BUS.addListener(this::tick);
        NeoForge.EVENT_BUS.addListener((RenderFrameEvent.Post event) -> renderedFrames++);
    }

    private void tick(ClientTickEvent.Post event) {
        var client = Minecraft.getInstance();
        switch (stage) {
            case 0 -> openSettings(client);
            case 1, 24 -> openWorld(client);
            case 2 -> startMeasuring(client);
            case 3 -> checkPresentations(client);
            case 4 -> checkIrisActive(client);
            case 5 -> checkIrisRecovery(client);
            case 6 -> waitForReload();
            case 7 -> checkReloadedPresentations(client);
            case 8, 10 -> checkDisabled(client);
            case 9 -> checkReenabled(client);
            case 11, 12 -> checkReadback(client);
            case 13, 15, 16, 17, 19, 20, 21, 22, 23 -> checkFrame(client);
            case 18 -> checkNotifications(client);
            default -> {}
        }
    }

    private void openSettings(Minecraft client) {
        if (!(client.gui.screen() instanceof TitleScreen title) || client.gui.overlay() != null) {
            return;
        }
        menu = title;
        client.gui.setScreen(settingsScreen(title));
        stage = 1;
    }

    private Screen settingsScreen(Screen parent) {
        var mods = ModList.get();
        var mod = mods.getModContainerById("cbbg").orElseThrow();
        if (mods.getModContainerById("cbbg_lib").isEmpty()) {
            throw new IllegalStateException("CBBG library is missing from the NeoForge mod list");
        }
        var factory = IConfigScreenFactory.getForMod(mod.getModInfo()).orElseThrow();
        var settings = factory.createScreen(mod, parent);
        if (!configScreen.isInstance(settings)) {
            throw new IllegalStateException("NeoForge factory did not create CBBG settings");
        }
        return settings;
    }

    private void openWorld(Minecraft client) {
        if (stage == 24) {
            if (Objects.requireNonNull(locales).advance(client)) {
                locales = null;
                enterWorld(client);
            }
            return;
        }
        if (++ticks < 12) {
            return;
        }
        if (!configScreen.isInstance(client.gui.screen())) {
            throw new IllegalStateException("CBBG settings did not stay open");
        }
        LOGGER.info("CBBG_SMOKE_SETTINGS_OK");
        if (restarting) {
            enterWorld(client);
            return;
        }
        DebugSmoke.checkProfiles();
        locales = new LocaleSmoke(client, () -> settingsScreen(Objects.requireNonNull(menu)));
        stage = 24;
    }

    private void enterWorld(Minecraft client) {
        client.gui.setScreen(menu);
        client.createWorldOpenFlows().openWorld(WORLD_SAVE, () -> {});
        stage = 2;
    }

    private void startMeasuring(Minecraft client) {
        if (inWorld(client)) {
            initialPresentations = presentations();
            ticks = 0;
            stage = restarting ? 10 : 3;
        }
    }

    private void checkPresentations(Minecraft client) {
        if (!inWorld(client)) {
            return;
        }
        long presentations = presentations() - initialPresentations;
        if (presentations < 24) {
            return;
        }
        if (format(client) != GpuFormat.RGBA16_FLOAT) {
            throw new IllegalStateException("Expected an RGBA16_FLOAT main render target");
        }
        LOGGER.info("CBBG_SMOKE_WORLD_OK format=RGBA16_FLOAT presentations={}", presentations);
        DebugSmoke.check(client, "ENABLED", false);
        PackagedTargetAllocation.verify(List.of(GpuFormat.RGBA16_FLOAT, GpuFormat.RGBA8_UNORM));
        LOGGER.info("CBBG_SMOKE_ALLOCATION_OK requested=RGBA16_FLOAT fallback=RGBA8_UNORM");
        startReadback(1);
        stage = 11;
    }

    private void startReadback(int factor) {
        var path = Path.of("cbbg-readback-" + factor + ".png").toAbsolutePath();
        readback = PackagedReadback.capture(GpuFormat.RGBA16_FLOAT, factor, path);
    }

    private void checkReadback(Minecraft client) {
        var pending = Objects.requireNonNull(readback);
        if (!pending.isDone()) {
            return;
        }
        pending.join();
        if (stage == 11) {
            startReadback(2);
            stage = 12;
            return;
        }
        LOGGER.info("CBBG_SMOKE_READBACK_OK format=RGBA16_FLOAT native=2x2 downscaled=1x1");
        setScreenshotMode(client, true);
    }

    private void checkFrame(Minecraft client) {
        switch (stage) {
            case 13, 22 -> waitForWorldScreenshot(client);
            case 15 -> captureAfterPresentation(client, true);
            case 16 -> waitForDemoScreenshot(client);
            case 17 -> captureAfterPresentation(client, false);
            case 19 -> checkWindow(client);
            case 20 -> waitForWorldExit(client);
            case 21 -> checkWorldReentry(client);
            case 23 -> checkShaderFailure(client);
            default -> throw new IllegalStateException("Unexpected frame check stage " + stage);
        }
    }

    private void setScreenshotMode(Minecraft client, boolean demo) {
        String mode = demo ? "demo" : "enabled";
        Objects.requireNonNull(client.getConnection()).sendCommand("cbbg mode set " + mode);
        initialPresentations = presentations();
        stage = demo ? 15 : 17;
    }

    private void captureAfterPresentation(Minecraft client, boolean demo) {
        if (!inWorld(client) || presentations() == initialPresentations) {
            return;
        }
        if (format(client) != GpuFormat.RGBA16_FLOAT) {
            throw new IllegalStateException("Expected RGBA16_FLOAT after switching screenshot mode");
        }
        if (demo) {
            DebugSmoke.check(client, "DEMO", false);
        }
        readback = WorldScreenshot.capture(
                client.gameRenderer.mainRenderTarget(), Math.toIntExact(counter(shownFrame)), demo);
        stage = demo ? 16 : 13;
    }

    private void waitForDemoScreenshot(Minecraft client) {
        var pending = Objects.requireNonNull(readback);
        if (pending.isDone()) {
            pending.join();
            setScreenshotMode(client, false);
        }
    }

    private void waitForWorldScreenshot(Minecraft client) {
        var pending = Objects.requireNonNull(readback);
        if (!pending.isDone()) {
            return;
        }
        pending.join();
        if (stage == 13) {
            readback = WorldScreenshot.captureFixture(
                    client.gameRenderer.mainRenderTarget(), Math.toIntExact(counter(shownFrame)));
            stage = 22;
            return;
        }
        try {
            shaderFailure = new ShaderFailureSmoke(client, presentations());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        stage = 23;
    }

    private void checkShaderFailure(Minecraft client) {
        if (!inWorld(client) || !Objects.requireNonNull(shaderFailure).advance(client, presentations())) {
            return;
        }
        shaderFailure = null;
        if (ModList.get().isLoaded("iris")) {
            iris = new IrisSmoke();
            iris.enable();
            stage = 4;
            return;
        }
        startWindowCheck(client);
    }

    private void checkIrisActive(Minecraft client) {
        if (inWorld(client) && Objects.requireNonNull(iris).captureAndDisable(client, presentations(), renderedFrames)) {
            LOGGER.info("CBBG_SMOKE_IRIS_ACTIVE_OK format=RGBA8_UNORM");
            stage = 5;
        }
    }

    private void checkIrisRecovery(Minecraft client) {
        if (inWorld(client) && Objects.requireNonNull(iris).recovered(client, presentations())) {
            LOGGER.info("CBBG_SMOKE_IRIS_RECOVERY_OK format=RGBA16_FLOAT");
            startWindowCheck(client);
        }
    }

    private void startWindowCheck(Minecraft client) {
        windowSmoke = new WindowSmoke(client);
        stage = 19;
    }

    private void checkWindow(Minecraft client) {
        if (inWorld(client) && Objects.requireNonNull(windowSmoke).advance(client, presentations())) {
            windowSmoke = null;
            previousLevel = Objects.requireNonNull(client.level);
            client.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
            stage = 20;
        }
    }

    private void waitForWorldExit(Minecraft client) {
        if (client.level != null || client.getConnection() != null
                || !(client.gui.screen() instanceof TitleScreen) || client.gui.overlay() != null) {
            return;
        }
        LOGGER.info("CBBG_SMOKE_WORLD_EXIT_OK connected=false");
        initialPresentations = -1;
        client.createWorldOpenFlows().openWorld(WORLD_SAVE, () -> {});
        stage = 21;
    }

    @SuppressWarnings("ReferenceEquality") // Re-entry must create a distinct client level instance.
    private void checkWorldReentry(Minecraft client) {
        if (!inWorld(client) || client.getConnection() == null) {
            return;
        }
        if (client.level == previousLevel) {
            throw new AssertionError("Reopening the save reused the disconnected client level");
        }
        if (initialPresentations < 0) {
            initialPresentations = presentations();
            return;
        }
        long draws = presentations() - initialPresentations;
        if (draws < 24) {
            return;
        }
        if (format(client) != GpuFormat.RGBA16_FLOAT) {
            throw new AssertionError("Expected an RGBA16_FLOAT target after rejoining the world");
        }
        LOGGER.info("CBBG_SMOKE_WORLD_REENTRY_OK format=RGBA16_FLOAT presentations={}", draws);
        previousLevel = null;
        startReload(client);
    }

    private void startReload(Minecraft client) {
        reload = client.reloadResourcePacks();
        stage = 6;
    }

    private void waitForReload() {
        var pending = Objects.requireNonNull(reload);
        if (pending.isDone()) {
            pending.join();
            initialPresentations = presentations();
            stage = 7;
        }
    }

    private void checkReloadedPresentations(Minecraft client) {
        if (!inWorld(client)) {
            return;
        }
        long presentations = presentations() - initialPresentations;
        if (presentations < 24) {
            return;
        }
        if (format(client) != GpuFormat.RGBA16_FLOAT) {
            throw new IllegalStateException("Expected an RGBA16_FLOAT main render target after resource reload");
        }
        LOGGER.info("CBBG_SMOKE_RELOAD_OK format=RGBA16_FLOAT presentations={}", presentations);
        Objects.requireNonNull(client.getConnection()).sendCommand("cbbg mode set disabled");
        initialPresentations = presentations();
        ticks = 0;
        stage = 8;
    }

    private void checkDisabled(Minecraft client) {
        if (!inWorld(client) || ++ticks < 12) {
            return;
        }
        if (format(client) != GpuFormat.RGBA8_UNORM || presentations() != initialPresentations) {
            throw new IllegalStateException("Disabling CBBG did not restore RGBA8_UNORM and stop dithering");
        }
        if (restarting) {
            LOGGER.info("CBBG_SMOKE_RESTART_OK format=RGBA8_UNORM presentations=0");
        } else {
            LOGGER.info("CBBG_SMOKE_DISABLED_OK format=RGBA8_UNORM presentations=0");
            DebugSmoke.check(client, "DISABLED", false);
        }
        Objects.requireNonNull(client.getConnection()).sendCommand("cbbg mode set enabled");
        stage = 9;
    }

    private void checkReenabled(Minecraft client) {
        if (!inWorld(client)) {
            return;
        }
        long presentations = presentations() - initialPresentations;
        if (presentations < 24) {
            return;
        }
        if (format(client) != GpuFormat.RGBA16_FLOAT) {
            throw new IllegalStateException("Enabling CBBG did not restore RGBA16_FLOAT");
        }
        if (restarting) {
            LOGGER.info("CBBG_SMOKE_CACHE_RECOVERY_OK format=RGBA16_FLOAT presentations={}", presentations);
            Objects.requireNonNull(client.getConnection()).sendCommand("cbbg mode set disabled");
            finish(client);
            return;
        }
        LOGGER.info("CBBG_SMOKE_REENABLED_OK format=RGBA16_FLOAT presentations={}", presentations);
        Objects.requireNonNull(client.getConnection()).sendCommand("cbbg mode set disabled");
        initialPresentations = presentations();
        stage = 18;
    }

    private void checkNotifications(Minecraft client) {
        if (!inWorld(client)) {
            return;
        }
        if (presentations() != initialPresentations) {
            throw new IllegalStateException("Regeneration resumed dithering while disabled");
        }
        if (format(client) != GpuFormat.RGBA8_UNORM) {
            if (generation != null) {
                throw new IllegalStateException("Regeneration changed the disabled framebuffer format");
            }
            return;
        }
        if (generation == null) {
            generation = new GenerationSmoke();
        }
        if (generation.advance(client)) {
            finish(client);
        }
    }

    private void finish(Minecraft client) {
        stage = 14;
        client.stop();
    }

    static @Nullable GpuFormat format(Minecraft client) {
        var texture = client.gameRenderer.mainRenderTarget().getColorTexture();
        return texture == null ? null : texture.getFormat();
    }

    private static boolean inWorld(Minecraft client) {
        return client.level != null && client.gui.screen() == null && client.gui.overlay() == null;
    }

    private static Class<?> releaseClass(String name) {
        try {
            return Class.forName(ReleaseMapping.className(name), false, PackagedSmoke.class.getClassLoader());
        } catch (ClassNotFoundException failure) {
            throw new IllegalStateException("Cannot resolve optimized CBBG class " + name, failure);
        }
    }

    private static Field controllerField(String declaration) {
        return releaseField(DITHER_CONTROLLER, declaration);
    }

    static Field releaseField(String owner, String declaration) {
        try {
            var field = releaseClass(owner).getDeclaredField(ReleaseMapping.memberName(owner, declaration));
            if (!field.trySetAccessible()) {
                throw new IllegalStateException("Cannot access the optimized CBBG field " + declaration);
            }
            return field;
        } catch (NoSuchFieldException failure) {
            throw new IllegalStateException("Cannot resolve the optimized CBBG field " + declaration, failure);
        }
    }

    private long presentations() {
        return counter(presentationCounter);
    }

    private static long counter(Field field) {
        try {
            return field.getLong(null);
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException("Cannot read the optimized CBBG field " + field.getName(), failure);
        }
    }
}
