package com.qb20nh.cbbg.parity;

import static com.qb20nh.cbbg.parity.ClassicSettingsControls.click;
import static com.qb20nh.cbbg.parity.ClassicSettingsControls.titleIs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import org.jspecify.annotations.NullMarked;

/** Checks notification delivery through the real packaged config screen. */
@NullMarked
final class ForgeNotificationSmoke {
  static final Path MANIFEST = Path.of(".cbbg/stbn_128x128x16.sha256");
  private static final String GENERATE = "cbbg.config.button.generate_stbn";
  private static final boolean MEASURE_GENERATION =
      Boolean.getBoolean("cbbg.test.forge.measureGeneration");
  private static final String CHANNELS =
      Objects.requireNonNullElse(
          System.getProperty("cbbg.test.forge.notificationChannels"), "both");
  private static final boolean EXPECT_CHAT = CHANNELS.equals("both") || CHANNELS.equals("chat");
  private static final boolean EXPECT_TOAST = CHANNELS.equals("both") || CHANNELS.equals("toast");
  private static final long TOAST_OBSERVATION_NANOS = 1_000_000_000L;
  private static final long CONTROL_NANOS = 2_000_000_000L;

  private enum Phase {
    OPEN,
    CANCEL,
    CANCELLED,
    BASELINE,
    CONFIRM,
    GENERATING,
    SETTLED,
    RETURNED
  }

  private final Screen settings;
  private final Screen parent;
  private final String warmManifest;
  private Phase phase = Phase.OPEN;
  private long drawsBeforeClosing;
  private long controlDeadline;

  ForgeNotificationSmoke(Minecraft client, Screen settings, Screen parent) throws Exception {
    if (!titleIs(settings, "cbbg.config.title")) {
      throw new AssertionError("Expected the CBBG settings screen");
    }
    this.settings = settings;
    this.parent = parent;
    this.warmManifest = Files.readString(MANIFEST);
    Files.writeString(Path.of("notifications-warm.sha256"), warmManifest);
    client.setScreen(settings);
  }

  boolean tick(Minecraft client) throws IOException {
    switch (phase) {
      case OPEN -> {
        requireScreen(client, settings);
        click(settings, GENERATE);
        phase = Phase.CANCEL;
      }
      case CANCEL -> {
        click(confirmation(client), "gui.no");
        phase = Phase.CANCELLED;
      }
      case CANCELLED -> checkCancellation(client);
      case BASELINE, SETTLED -> finishTimingControl(client);
      case CONFIRM -> {
        if (MEASURE_GENERATION) recordTiming("generation-start");
        click(confirmation(client), "gui.yes");
        requireScreen(client, settings);
        if (Files.exists(MANIFEST))
          throw new AssertionError("Confirmation did not invalidate the cache");
        phase = Phase.GENERATING;
      }
      case GENERATING -> {
        if (generationReady()) verifyGeneration(client);
      }
      case RETURNED -> {
        return verifyReturned(client);
      }
    }
    return false;
  }

  private void checkCancellation(Minecraft client) throws IOException {
    requireScreen(client, settings);
    if (!Files.readString(MANIFEST).equals(warmManifest)
        || ClassicNotificationObservation.started()
        || ClassicNotificationObservation.completed()
        || ClassicNotificationObservation.chatCount(client, "generating") != 0
        || ClassicNotificationObservation.chatCount(client, "complete") != 0) {
      throw new AssertionError("Cancellation changed noise or displayed a notification");
    }
    System.out.println("CBBG_FORGE_NOTIFICATION_CANCEL unchanged");
    if (MEASURE_GENERATION) {
      recordTiming("baseline-start");
      controlDeadline = System.nanoTime() + CONTROL_NANOS;
      phase = Phase.BASELINE;
      return;
    }
    click(settings, GENERATE);
    phase = Phase.CONFIRM;
  }

  private void finishTimingControl(Minecraft client) {
    if (System.nanoTime() < controlDeadline) return;
    if (phase == Phase.BASELINE) {
      recordTiming("baseline-end");
      click(settings, GENERATE);
      phase = Phase.CONFIRM;
    } else {
      recordTiming("settled-end");
      closeSettings(client);
    }
  }

  private boolean generationReady() {
    if (EXPECT_TOAST) {
      if (!ClassicNotificationObservation.completed()) return false;
    } else {
      if (!Files.isRegularFile(MANIFEST)) return false;
      if (controlDeadline == 0) controlDeadline = System.nanoTime() + TOAST_OBSERVATION_NANOS;
      if (System.nanoTime() < controlDeadline) return false;
    }
    return true;
  }

  private void verifyGeneration(Minecraft client) throws IOException {
    if (MEASURE_GENERATION) recordTiming("generation-end");
    if (ClassicNotificationObservation.started() != EXPECT_TOAST
        || ClassicNotificationObservation.completed() != EXPECT_TOAST) {
      throw new AssertionError("Unexpected rendered generation toast for " + CHANNELS);
    }
    checkChat(client, "generating", ChatFormatting.YELLOW);
    checkChat(client, "complete", ChatFormatting.GREEN);
    if (!Files.readString(MANIFEST).equals(warmManifest)) {
      throw new AssertionError("Confirmed regeneration changed the deterministic manifest");
    }
    Files.copy(MANIFEST, Path.of("notifications-complete.sha256"));
    capture(client, "notifications-complete.png");
    if (MEASURE_GENERATION) {
      recordTiming("settled-start");
      controlDeadline = System.nanoTime() + CONTROL_NANOS;
      phase = Phase.SETTLED;
    } else {
      closeSettings(client);
    }
  }

  private boolean verifyReturned(Minecraft client) throws IOException {
    if (client.level == null || client.player == null || client.screen != null) {
      throw new AssertionError("The notification test did not return to the world");
    }
    if (ForgePackagedSmoke.ditherDraws() - drawsBeforeClosing < 6) return false;
    ClassicOpenGlLifecycle.checkTarget(client);
    capture(client, "notifications-world.png");
    System.out.println(
        "CBBG_FORGE_NOTIFICATION_RESULT confirmations=2 chat="
            + (EXPECT_CHAT ? 2 : 0)
            + " toasts="
            + (EXPECT_TOAST ? 2 : 0));
    return true;
  }

  private void closeSettings(Minecraft client) {
    drawsBeforeClosing = ForgePackagedSmoke.ditherDraws();
    click(settings, "cbbg.config.button.done");
    requireScreen(client, parent);
    parent.onClose();
    phase = Phase.RETURNED;
  }

  private static void recordTiming(String marker) {
    long nanos = System.nanoTime();
    long cpu = ProcessHandle.current().info().totalCpuDuration().orElseThrow().toNanos();
    var runtime = Runtime.getRuntime();
    System.out.println(
        "CBBG_FORGE_NOISE_TIMING "
            + marker
            + " nanos="
            + nanos
            + " cpu="
            + cpu
            + " heap="
            + (runtime.totalMemory() - runtime.freeMemory()));
  }

  @SuppressWarnings("ReferenceEquality") // The confirmation must restore the same screen instance.
  private static void requireScreen(Minecraft client, Screen expected) {
    if (client.screen != expected) throw new AssertionError("Unexpected screen after click");
  }

  private static ConfirmScreen confirmation(Minecraft client) {
    if (client.screen instanceof ConfirmScreen confirm
        && titleIs(confirm, "cbbg.config.confirm.regenerate_stbn.title")) return confirm;
    throw new AssertionError("Expected the noise regeneration confirmation");
  }

  private static void checkChat(Minecraft client, String state, ChatFormatting color) {
    int expected = EXPECT_CHAT ? 1 : 0;
    if (ClassicNotificationObservation.chatCount(client, state) != expected
        || ClassicNotificationObservation.chatCount(client, state, color) != expected) {
      throw new AssertionError("Unexpected generation chat for " + CHANNELS + ": " + state);
    }
  }

  private static void capture(Minecraft client, String name) throws IOException {
    try (var image = Screenshot.takeScreenshot(client.getMainRenderTarget())) {
      image.writeToFile(Path.of(name));
    }
  }
}
