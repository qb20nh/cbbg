package com.qb20nh.cbbg.parity.neoforge;

import com.mojang.logging.LogUtils;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/** Observes actual command-triggered generation and the NeoForge tick callback. */
@NullMarked
final class GenerationSmoke {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String GENERATING = "generating";
    private static final String COMPLETE = "complete";

    private final Field pending = PackagedSmoke.releaseField(
            "com.qb20nh.cbbg.render.GenerationNotifications", "java.util.concurrent.CompletableFuture pending");
    private final Field toastId = PackagedSmoke.releaseField("com.qb20nh.cbbg.render.NotificationPlatform",
            "net.minecraft.client.gui.components.toasts.SystemToast$SystemToastId toastId");
    private final Field chatMessages = field(ChatComponent.class, "allMessages");
    private final Field toastLines = field(SystemToast.class, "messageLines");
    private @Nullable CompletableFuture<?> generation;
    private boolean muted;
    private int settledTicks;

    boolean advance(Minecraft client) {
        if (generation == null) {
            start(client);
            return false;
        }
        if (read(pending, null) != null || settledTicks++ < 2) {
            return false;
        }
        if (!generation.isDone()) {
            throw new AssertionError("The generation notification settled before regeneration finished");
        }
        generation.join();
        checkFeedback(client, COMPLETE);
        LOGGER.info("CBBG_SMOKE_GENERATION_{}_OK format=RGBA8_UNORM presentations=0",
                muted ? "MUTED" : "NOTIFIED");
        if (muted) {
            setNotifications(client, true);
            return true;
        }
        muted = true;
        generation = null;
        settledTicks = 0;
        return false;
    }

    private void start(Minecraft client) {
        setNotifications(client, !muted);
        client.gui.hud.getChat().clearMessages(false);
        client.gui.toastManager().clear();
        Objects.requireNonNull(client.getConnection()).sendCommand("cbbg stbn generate");
        generation = (CompletableFuture<?>) Objects.requireNonNull(read(pending, null),
                "The regeneration command did not start a notification");
        checkFeedback(client, GENERATING);
    }

    private static void setNotifications(Minecraft client, boolean enabled) {
        var connection = Objects.requireNonNull(client.getConnection());
        connection.sendCommand("cbbg notification chat " + enabled);
        connection.sendCommand("cbbg notification toast " + enabled);
    }

    private void checkFeedback(Minecraft client, String state) {
        checkChat(client, state);
        checkToast(client, state);
    }

    private void checkChat(Minecraft client, String state) {
        List<?> messages = (List<?>) Objects.requireNonNull(read(chatMessages, client.gui.hud.getChat()));
        String generating = Component.translatable("cbbg.chat.stbn." + GENERATING).getString();
        String complete = Component.translatable("cbbg.chat.stbn." + COMPLETE).getString();
        var text = messages.stream().map(item -> ((GuiMessage) item).content().getString()).toList();
        long started = text.stream().filter(value -> value.endsWith(generating)).count();
        long finished = text.stream().filter(value -> value.endsWith(complete)).count();
        int expectedStarted = muted ? 0 : 1;
        int expectedFinished = !muted && state.equals(COMPLETE) ? 1 : 0;
        if (started != expectedStarted || finished != expectedFinished) {
            throw new AssertionError("Unexpected generation chat counts: " + started + " started, " + finished + " finished");
        }
    }

    private void checkToast(Minecraft client, String state) {
        var toast = client.gui.toastManager().getToast(SystemToast.class, Objects.requireNonNull(read(toastId, null)));
        if (muted) {
            if (toast != null) {
                throw new AssertionError("Regeneration displayed a muted toast");
            }
            return;
        }
        if (toast == null) {
            throw new AssertionError("Missing generation toast for " + state);
        }
        String expected = Component.translatable("cbbg.toast.stbn." + state).getString();
        String actual = toastText(toast);
        if (!actual.replaceAll("\\s+", "").equals(expected.replaceAll("\\s+", ""))) {
            throw new AssertionError("Expected generation toast '" + expected + "', got '" + actual + "'");
        }
    }

    private String toastText(SystemToast toast) {
        var lines = (List<?>) Objects.requireNonNull(read(toastLines, toast));
        StringBuilder text = new StringBuilder();
        for (Object line : lines) {
            FormattedCharSequence.class.cast(line).accept((index, style, codePoint) -> {
                text.appendCodePoint(codePoint);
                return true;
            });
        }
        return text.toString();
    }

    private static Field field(Class<?> owner, String name) {
        try {
            var field = owner.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (NoSuchFieldException failure) {
            throw new LinkageError("Could not find Minecraft notification field " + name, failure);
        }
    }

    private static @Nullable Object read(Field field, @Nullable Object instance) {
        try {
            return field.get(instance);
        } catch (IllegalAccessException failure) {
            throw new LinkageError("Could not read notification field " + field.getName(), failure);
        }
    }
}
