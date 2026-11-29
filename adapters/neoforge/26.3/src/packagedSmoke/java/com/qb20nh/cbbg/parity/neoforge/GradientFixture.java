package com.qb20nh.cbbg.parity.neoforge;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;
import org.jspecify.annotations.NullMarked;

/** An RGBA16F ramp and flat color uploaded to the installed client's main target. */
@NullMarked
final class GradientFixture {
    private static final int CHANNELS = 4;

    private GradientFixture() {}

    static void upload(RenderTarget target) {
        int width = target.width;
        int height = target.height;
        ByteBuffer pixels = ByteBuffer.allocateDirect(width * height * CHANNELS * Short.BYTES)
                .order(ByteOrder.nativeOrder());
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                for (int channel = 0; channel < CHANNELS; channel++) {
                    pixels.putShort(sample(x, y, width, height, channel));
                }
            }
        }
        pixels.flip();
        RenderSystem.getDevice().createCommandEncoder().writeToTexture(
                Objects.requireNonNull(target.getColorTexture()), pixels, 0, 0, 0, 0, width, height);
    }

    static void verifySource(int width, int height, byte[] bytes) {
        var pixels = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                for (int channel = 0; channel < CHANNELS; channel++) {
                    if (pixels.get() != sample(x, y, width, height, channel)) {
                        throw new AssertionError("Fixture upload differs at " + x + "," + y + " channel " + channel);
                    }
                }
            }
        }
    }

    private static short sample(int x, int y, int width, int height, int channel) {
        boolean gradient = y < height / 2;
        float ramp = (float) x / width;
        return Float.floatToFloat16(switch (channel) {
            case 0 -> gradient ? ramp : 127.25f / 255;
            case 1 -> gradient ? 1 - ramp : 64.375f / 255;
            case 2 -> gradient ? 0.125f + ramp * 0.5f : 192.125f / 255;
            case 3 -> 0.375f;
            default -> throw new IllegalArgumentException("Unexpected fixture channel " + channel);
        });
    }
}
