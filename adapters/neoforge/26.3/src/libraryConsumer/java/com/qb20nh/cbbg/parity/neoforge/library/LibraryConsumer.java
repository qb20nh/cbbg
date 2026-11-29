package com.qb20nh.cbbg.parity.neoforge.library;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import com.qb20nh.cbbg.api.DitherOptions;
import com.qb20nh.cbbg.api.Dithering;
import com.qb20nh.cbbg.api.NoiseVolume;
import com.qb20nh.cbbg.library.CbbgLibrary;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.resources.Identifier;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.jspecify.annotations.NullMarked;
import org.slf4j.Logger;

/** Installed consumer of the standalone, processed CBBG Lib archive. */
@NullMarked
@Mod(value = "cbbg_neoforge_library_consumer", dist = Dist.CLIENT)
public final class LibraryConsumer {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Identifier SHADER = Identifier.fromNamespaceAndPath("cbbg", "shaders/include/dither.glsl");
    private boolean checked;

    public LibraryConsumer() {
        NeoForge.EVENT_BUS.addListener(this::check);
    }

    private void check(ClientTickEvent.Post event) {
        Minecraft client = Minecraft.getInstance();
        if (checked || !(client.gui.screen() instanceof TitleScreen) || client.gui.overlay() != null) {
            return;
        }
        checked = true;
        ModList mods = ModList.get();
        if (mods.isLoaded("cbbg") || !mods.isLoaded("cbbg_lib")
                || NoiseVolume.class.getModule() != CbbgLibrary.class.getModule()) {
            throw new AssertionError("The utility API must resolve from the standalone CBBG Lib module");
        }
        verifyCpuApi();
        LOGGER.info("CBBG_NEOFORGE_LIBRARY_OK backend={} algorithm={} shaderSha256={}",
                RenderSystem.getDevice().getDeviceInfo().backendName(), NoiseVolume.algorithmVersion(), shaderHash(client));
        client.stop();
    }

    private static void verifyCpuApi() {
        var noise = NoiseVolume.generate(4, 2, 2, 42);
        if (NoiseVolume.algorithmVersion() != 3 || noise.pixelABGR(0, 0, 0) != 0xfff77887
                || noise.pixelABGR(-1, -1, -1) != 0xffb738d7 || noise.frameRGBA(1).length != 32) {
            throw new AssertionError("The published utility noise fixture changed");
        }
        float[] pixels = {0, 0.5f, 1, 0.25f, 1, 0.25f, 0, 0.75f};
        byte[] actual = Dithering.rgba8(pixels, 2, 1, noise, 0, new DitherOptions(2, 1, 1, true));
        byte[] expected = {0, (byte) 128, (byte) 255, 64, 1, (byte) 191, (byte) 255, (byte) 191};
        if (!Arrays.equals(actual, expected)) {
            throw new AssertionError("The public CPU dither fixture changed: " + Arrays.toString(actual));
        }
    }

    private static String shaderHash(Minecraft client) {
        try (var stream = client.getResourceManager().getResourceOrThrow(SHADER).open()) {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(stream.readAllBytes()));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        } catch (NoSuchAlgorithmException failure) {
            throw new AssertionError(failure);
        }
    }
}
