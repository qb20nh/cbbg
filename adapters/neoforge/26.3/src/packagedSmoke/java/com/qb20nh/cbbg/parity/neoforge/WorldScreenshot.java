package com.qb20nh.cbbg.parity.neoforge;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import com.qb20nh.cbbg.reference.DitherReference;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.zip.GZIPOutputStream;
import net.minecraft.client.Screenshot;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/** Compares the installed game's main-target screenshot to an independent CPU reference. */
@NullMarked
final class WorldScreenshot {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int NOISE_SIZE = 128;
    private static final double STRENGTH = 2;

    private WorldScreenshot() {}

    static CompletableFuture<@Nullable Void> capture(RenderTarget target, int noiseFrame, boolean demo) {
        return capture(target, noiseFrame, demo ? Scene.DEMO : Scene.WORLD);
    }

    static CompletableFuture<@Nullable Void> captureFixture(RenderTarget target, int noiseFrame) {
        GradientFixture.upload(target);
        return capture(target, noiseFrame, Scene.FIXTURE);
    }

    private static CompletableFuture<@Nullable Void> capture(RenderTarget target, int noiseFrame, Scene scene) {
        int width = target.width;
        int height = target.height;
        String stem = "cbbg-" + scene.name().toLowerCase(Locale.ROOT);
        var source = copySource(target, width, height);
        CompletableFuture<int[]> screenshot = new CompletableFuture<>();
        Screenshot.takeScreenshot(target, image -> {
            try (image) {
                if (image.getWidth() != width || image.getHeight() != height) {
                    throw new AssertionError("World screenshot dimensions changed");
                }
                image.writeToFile(Path.of(stem + "-screenshot.png"));
                screenshot.complete(image.getPixels());
            } catch (IOException | RuntimeException | AssertionError failure) {
                screenshot.completeExceptionally(failure);
            }
        });
        return source.<int[], @Nullable Void>thenCombine(screenshot, (bytes, pixels) -> {
            if (scene == Scene.FIXTURE) {
                GradientFixture.verifySource(width, height, bytes);
            }
            verify(width, height, noiseFrame, bytes, pixels, stem, scene);
            return null;
        });
    }

    private static CompletableFuture<byte[]> copySource(RenderTarget target, int width, int height) {
        CompletableFuture<byte[]> result = new CompletableFuture<>();
        var device = RenderSystem.getDevice();
        int size = width * height * 8;
        var buffer = device.createBuffer(() -> "CBBG screenshot source", 9, size);
        try {
            device.createCommandEncoder().copyTextureToBuffer(
                    Objects.requireNonNull(target.getColorTexture()), buffer, 0, () -> {
                        try (buffer; var mapped = buffer.map(true, false)) {
                            byte[] raw = new byte[size];
                            mapped.data().get(raw);
                            result.complete(raw);
                        } catch (RuntimeException failure) {
                            result.completeExceptionally(failure);
                        }
                    }, 0);
        } catch (RuntimeException failure) {
            buffer.close();
            result.completeExceptionally(failure);
        }
        return result;
    }

    private static void verify(
            int width, int height, int noiseFrame, byte[] bytes, int[] screenshot, String stem, Scene scene) {
        Path tile = Path.of(".cbbg", "stbn_128x128x64_" + noiseFrame + ".png");
        ShortBuffer source = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
        var comparison = new Comparison(width, scene == Scene.DEMO);
        try (var stream = Files.newInputStream(tile);
             var noise = NativeImage.read(stream);
             var reference = new NativeImage(width, height, false)) {
            if (noise.getWidth() != NOISE_SIZE || noise.getHeight() != NOISE_SIZE) {
                throw new AssertionError("Wrong noise tile dimensions");
            }
            for (int y = 0; y < height; y++) {
                int gpuY = height - 1 - y;
                for (int x = 0; x < width; x++) {
                    int observed = screenshot[y * width + x];
                    if (observed >>> 24 != 255) {
                        throw new AssertionError("World screenshot alpha was not opaque");
                    }
                    int tilePixel = noise.getPixel(x % NOISE_SIZE, gpuY % NOISE_SIZE);
                    int expected = 0xff000000;
                    for (int channel = 0; channel < 3; channel++) {
                        int shift = 16 - 8 * channel;
                        int noiseByte = tilePixel >>> shift & 255;
                        float sample = Float.float16ToFloat(source.get((gpuY * width + x) * 4 + channel));
                        int actual = observed >>> shift & 255;
                        expected |= comparison.channel(sample, noiseByte, actual, x, y, channel) << shift;
                    }
                    reference.setPixel(x, y, expected);
                }
            }
            if (comparison.plain == 0 || comparison.twice == 0) {
                throw new AssertionError("World fixture cannot distinguish one dither pass");
            }
            reference.writeToFile(Path.of(stem + "-reference.png"));
            try (var output = new GZIPOutputStream(Files.newOutputStream(Path.of(stem + "-source.rgba16.gz")))) {
                output.write(bytes);
            }
            LOGGER.info("CBBG_SMOKE_{}_SCREENSHOT_OK frame={} plain={} double={} boundaryAdjustments={}",
                    scene, noiseFrame, comparison.plain, comparison.twice, comparison.adjusted);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private enum Scene {
        DEMO, WORLD, FIXTURE
    }

    private static boolean nearRoundingBoundary(float sample, int noiseByte, double strength) {
        double shifted = Math.clamp(sample, 0, 1) * 255.0 + (noiseByte / 255.0 - 0.5) * strength + 0.5;
        return Math.abs(shifted - Math.rint(shifted)) <= 0.0001;
    }

    private static final class Comparison {
        private final int width;
        private final boolean demo;
        private int plain;
        private int twice;
        private int adjusted;

        Comparison(int width, boolean demo) {
            this.width = width;
            this.demo = demo;
        }

        int channel(float sample, int noiseByte, int actual, int x, int y, int channel) {
            int once = DitherReference.channel(sample, noiseByte, STRENGTH, x, width, demo);
            boolean boundary = nearRoundingBoundary(sample, noiseByte, demo && x < width / 2 ? 0 : STRENGTH);
            if (!Float.isFinite(sample) || Math.abs(actual - once) > (boundary ? 1 : 0)) {
                throw new AssertionError("World screenshot differs at " + x + "," + y
                        + " channel " + channel + ": expected " + once + ", got " + actual);
            }
            if (boundary) {
                if (actual != once) adjusted++;
            } else if (!demo || x > width / 2) {
                if (once != DitherReference.channel(sample, noiseByte, 0, x, width, false)) plain++;
                if (once != DitherReference.channel(once / 255.0, noiseByte, STRENGTH, x, width, false)) twice++;
            }
            return once;
        }
    }
}
