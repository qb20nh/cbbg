package com.qb20nh.cbbg.parity.neoforge;

import com.mojang.renderpearl.api.GpuFormat;
import com.qb20nh.cbbg.gametest.IrisFixture;
import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/** Checks the installed shader pipeline and CBBG's return to RGBA16F after reload. */
@NullMarked
final class IrisSmoke {
    private @Nullable CompletableFuture<Boolean> screenshot;
    private long suspendedPresentations;

    void enable() {
        IrisFixture.installPack();
        IrisFixture.invoke(config(), "setShaderPackName", String.class, "cbbg-parity");
        setShaders(true);
    }

    boolean captureAndDisable(Minecraft client, long presentations) {
        var capture = screenshot;
        if (capture == null) {
            if (!usingShaderPack() || PackagedSmoke.format(client) != GpuFormat.RGBA8_UNORM) {
                return false;
            }
            if (Boolean.TRUE.equals(IrisFixture.iris("isFallback"))) {
                throw new IllegalStateException("Iris fell back instead of running the fixture shader");
            }
            suspendedPresentations = presentations;
            screenshot = captureShader(client);
            return false;
        }
        if (presentations != suspendedPresentations) {
            throw new IllegalStateException("CBBG presented while the Iris shader was active");
        }
        if (!capture.isDone()) {
            return false;
        }
        capture.join();
        setShaders(false);
        return true;
    }

    boolean recovered(Minecraft client, long presentations) {
        return !usingShaderPack() && PackagedSmoke.format(client) == GpuFormat.RGBA16_FLOAT
                && presentations > suspendedPresentations;
    }

    private static CompletableFuture<Boolean> captureShader(Minecraft client) {
        var capture = new CompletableFuture<Boolean>();
        Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                IrisFixture.assertFinalShader(image, "The final shader did not reach the screenshot");
                image.writeToFile(client.gameDirectory.toPath().resolve("cbbg-iris-active.png"));
                capture.complete(true);
            } catch (IOException | RuntimeException | AssertionError failure) {
                capture.completeExceptionally(failure);
            }
        });
        return capture;
    }

    private static Object config() {
        return Objects.requireNonNull(IrisFixture.iris("getIrisConfig"));
    }

    private static void setShaders(boolean enabled) {
        IrisFixture.invoke(config(), "setShadersEnabled", boolean.class, enabled);
        IrisFixture.saveAndReload();
    }

    private static boolean usingShaderPack() {
        try {
            Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            Object instance = api.getMethod("getInstance").invoke(null);
            return Boolean.TRUE.equals(api.getMethod("isShaderPackInUse").invoke(instance));
        } catch (ReflectiveOperationException failure) {
            throw new LinkageError("Cannot query the Iris shader pack", failure);
        }
    }
}
