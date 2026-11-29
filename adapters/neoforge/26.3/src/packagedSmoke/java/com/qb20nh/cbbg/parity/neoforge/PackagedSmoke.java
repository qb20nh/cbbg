package com.qb20nh.cbbg.parity.neoforge;

import com.mojang.logging.LogUtils;
import com.mojang.renderpearl.api.GpuFormat;
import com.qb20nh.cbbg.gametest.ReleaseMapping;
import java.lang.reflect.Field;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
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
    private final Class<?> configScreen = releaseClass(CONFIG_SCREEN);
    private final Field presentationCounter = presentationCounter();

    private int stage;
    private int ticks;
    private long initialPresentations;
    private @Nullable Screen menu;

    public PackagedSmoke() {
        NeoForge.EVENT_BUS.addListener(this::tick);
    }

    private void tick(ClientTickEvent.Post event) {
        var client = Minecraft.getInstance();
        switch (stage) {
            case 0 -> openSettings(client);
            case 1 -> openWorld(client);
            case 2 -> startMeasuring(client);
            case 3 -> checkPresentations(client);
            default -> {}
        }
    }

    private void openSettings(Minecraft client) {
        if (!(client.gui.screen() instanceof TitleScreen title) || client.gui.overlay() != null) {
            return;
        }
        var mods = ModList.get();
        var mod = mods.getModContainerById("cbbg").orElseThrow();
        if (mods.getModContainerById("cbbg_lib").isEmpty()) {
            throw new IllegalStateException("CBBG library is missing from the NeoForge mod list");
        }
        var factory = IConfigScreenFactory.getForMod(mod.getModInfo()).orElseThrow();
        var settings = factory.createScreen(mod, title);
        if (!configScreen.isInstance(settings)) {
            throw new IllegalStateException("NeoForge factory did not create CBBG settings");
        }
        menu = title;
        client.gui.setScreen(settings);
        stage = 1;
    }

    private void openWorld(Minecraft client) {
        if (++ticks < 12) {
            return;
        }
        if (!configScreen.isInstance(client.gui.screen())) {
            throw new IllegalStateException("CBBG settings did not stay open");
        }
        LOGGER.info("CBBG_SMOKE_SETTINGS_OK");
        client.gui.setScreen(menu);
        client.createWorldOpenFlows().openWorld("CbbgSmoke", () -> {});
        stage = 2;
    }

    private void startMeasuring(Minecraft client) {
        if (inWorld(client)) {
            initialPresentations = presentations();
            stage = 3;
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
        var texture = client.gameRenderer.mainRenderTarget().getColorTexture();
        if (texture == null || texture.getFormat() != GpuFormat.RGBA16_FLOAT) {
            throw new IllegalStateException("Expected an RGBA16_FLOAT main render target");
        }
        LOGGER.info("CBBG_SMOKE_WORLD_OK format={} presentations={}", texture.getFormat(), presentations);
        stage = 4;
        client.stop();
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

    private static Field presentationCounter() {
        try {
            var field = releaseClass(DITHER_CONTROLLER)
                    .getDeclaredField(ReleaseMapping.memberName(DITHER_CONTROLLER, "long presentations"));
            if (!field.trySetAccessible()) {
                throw new IllegalStateException("Cannot access the optimized CBBG presentation counter");
            }
            return field;
        } catch (NoSuchFieldException failure) {
            throw new IllegalStateException("Cannot resolve the optimized CBBG presentation counter", failure);
        }
    }

    private long presentations() {
        try {
            return presentationCounter.getLong(null);
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException("Cannot read the optimized CBBG presentation counter", failure);
        }
    }
}
