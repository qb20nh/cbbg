package com.qb20nh.cbbg.parity.neoforge;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.Window;
import com.mojang.logging.LogUtils;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.NullMarked;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.system.MemoryStack;
import org.slf4j.Logger;

/** Checks the installed client's native drawable and main-target recreation through SDL events. */
@NullMarked
final class WindowSmoke {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Size SMALL = new Size(854, 480);
    private final Size original;
    private Step step = Step.RESIZED;
    private Textures previous;
    private long readyAt = -1;

    WindowSmoke(Minecraft client) {
        Window window = client.getWindow();
        original = new Size(window.getWidth(), window.getHeight());
        if (window.isWindowFullscreen() || original.equals(SMALL)) {
            throw new AssertionError("Expected the initial windowed viewport");
        }
        previous = Textures.capture(client.gameRenderer.mainRenderTarget());
        resize(window, SMALL);
    }

    boolean advance(Minecraft client, long presentations) {
        Window window = client.getWindow();
        RenderTarget target = client.gameRenderer.mainRenderTarget();
        Size size = expectedSize();
        if (!drawableReady(window, target, size) || !previous.closed()) {
            readyAt = -1;
            return false;
        }
        if (readyAt < 0) {
            readyAt = presentations;
            return false;
        }
        long draws = presentations - readyAt;
        if (draws < 24) {
            return false;
        }
        LOGGER.info("CBBG_SMOKE_WINDOW_{}_OK size={}x{} fullscreen={} format=RGBA16_FLOAT presentations={} closed=true",
                step, size.width(), size.height(), step == Step.FULLSCREEN, draws);
        if (step == Step.RESTORED) {
            return true;
        }
        previous = Textures.capture(target);
        readyAt = -1;
        requestNext(window);
        return false;
    }

    private boolean drawableReady(Window window, RenderTarget target, Size size) {
        return window.isWindowFullscreen() == (step == Step.FULLSCREEN)
                && size.matches(window.getWidth(), window.getHeight())
                && size.matches(target.width, target.height)
                && size.equals(drawable(window))
                && Textures.capture(target).live();
    }

    private Size expectedSize() {
        return switch (step) {
            case RESIZED, WINDOWED -> SMALL;
            case FULLSCREEN, RESTORED -> original;
        };
    }

    private void requestNext(Window window) {
        switch (step) {
            case RESIZED -> {
                step = Step.FULLSCREEN;
                window.setFullscreen(true);
            }
            case FULLSCREEN -> {
                step = Step.WINDOWED;
                window.setFullscreen(false);
            }
            case WINDOWED -> {
                step = Step.RESTORED;
                resize(window, original);
            }
            default -> throw new IllegalStateException("Unexpected completed window check");
        }
    }

    private static void resize(Window window, Size size) {
        if (!SDLVideo.SDL_SetWindowSize(window.handle(), size.width(), size.height())) {
            throw new AssertionError("SDL window resize failed");
        }
    }

    private static Size drawable(Window window) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var width = stack.mallocInt(1);
            var height = stack.mallocInt(1);
            if (!SDLVideo.SDL_GetWindowSizeInPixels(window.handle(), width, height)) {
                throw new AssertionError("SDL drawable size unavailable");
            }
            return new Size(width.get(0), height.get(0));
        }
    }

    private enum Step {
        RESIZED, FULLSCREEN, WINDOWED, RESTORED
    }

    private record Size(int width, int height) {
        boolean matches(int actualWidth, int actualHeight) {
            return width == actualWidth && height == actualHeight;
        }
    }

    private record Textures(GpuTexture color, GpuTexture depth) {
        static Textures capture(RenderTarget target) {
            return new Textures(Objects.requireNonNull(target.getColorTexture()),
                    Objects.requireNonNull(target.getDepthTexture()));
        }

        boolean live() {
            return !color.isClosed() && !depth.isClosed() && color.getFormat() == GpuFormat.RGBA16_FLOAT;
        }

        boolean closed() {
            return color.isClosed() && depth.isClosed();
        }
    }
}
