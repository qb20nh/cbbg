package com.qb20nh.cbbg.parity;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraftforge.fml.ModList;
import org.jspecify.annotations.NullMarked;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

/** Samples complete world frames in a normal client on an isolated display. */
@NullMarked
public final class ForgeGameplayCapture {
  private static final String VARIANT =
      Objects.requireNonNullElse(System.getProperty("cbbg.test.forge.gameplay"), "");
  private static final long WARMUP_NANOS = 20_000_000_000L;
  private static final long SAMPLE_NANOS = 30_000_000_000L;
  private static final long[] INTERVALS = requested() ? new long[300_000] : new long[0];
  private static long warmupStart;
  private static long previousFrame = 0L;
  private static long elapsedNanos;
  private static long initialDitherDraws;
  private static int count = 0;
  private static Phase phase = Phase.WARMUP;

  private enum Phase {
    WARMUP,
    SAMPLING,
    FINISHED
  }

  private ForgeGameplayCapture() {}

  public static boolean requested() {
    return !VARIANT.isEmpty();
  }

  static void verifyMods() {
    if (!VARIANT.equals("absent") && !VARIANT.equals("disabled") && !VARIANT.equals("enabled")) {
      throw new AssertionError("Invalid gameplay variant " + VARIANT);
    }
    if (ModList.get().isLoaded("cbbg") == VARIANT.equals("absent")) {
      throw new AssertionError("Unexpected CBBG installation for " + VARIANT);
    }
  }

  static boolean tick(Minecraft client) throws IOException {
    if (client.level == null
        || client.player == null
        || client.screen != null
        || client.isPaused()) {
      if (phase != Phase.WARMUP) throw new AssertionError("Gameplay interrupted during capture");
      warmupStart = 0;
      return false;
    }
    long now = System.nanoTime();
    if (warmupStart == 0) warmupStart = now;
    if (phase == Phase.WARMUP && now - warmupStart >= WARMUP_NANOS) startSampling(client);
    if (phase != Phase.FINISHED) return false;
    saveFrames(client);
    return true;
  }

  private static void startSampling(Minecraft client) {
    verifyFormat(client);
    var player = Objects.requireNonNull(client.player);
    System.out.println(
        "CBBG_FORGE_GAMEPLAY_VIEW "
            + client.getWindow().getWidth()
            + " "
            + client.getWindow().getHeight()
            + " "
            + player.getX()
            + " "
            + player.getY()
            + " "
            + player.getZ()
            + " "
            + player.getXRot()
            + " "
            + player.getYRot());
    initialDitherDraws = ForgePackagedSmoke.ditherDraws();
    phase = Phase.SAMPLING;
    System.out.println(
        "CBBG_FORGE_GAMEPLAY_BACKEND "
            + GL11.glGetString(GL11.GL_VERSION)
            + " | "
            + GL11.glGetString(GL11.GL_RENDERER));
  }

  private static void saveFrames(Minecraft client) throws IOException {
    verifyFormat(client);
    long draws = ForgePackagedSmoke.ditherDraws() - initialDitherDraws;
    if (VARIANT.equals("enabled") ? draws < count : draws != 0) {
      throw new AssertionError(
          "Unexpected dither draw count " + draws + " for " + count + " intervals");
    }
    try (var writer =
        Files.newBufferedWriter(
            Path.of("gameplay-frame-intervals.txt"),
            StandardOpenOption.CREATE_NEW,
            StandardOpenOption.WRITE)) {
      for (int index = 0; index < count; index++) {
        writer.write(Long.toString(INTERVALS[index]));
        writer.newLine();
      }
    }
    System.out.println(
        "CBBG_FORGE_GAMEPLAY_PASS variant="
            + VARIANT
            + " frames="
            + count
            + " ditherDraws="
            + draws);
  }

  private static void verifyFormat(Minecraft client) {
    ForgePackagedSmoke.requireFormat(
        client.getMainRenderTarget(), VARIANT.equals("enabled") ? GL30.GL_RGBA16F : GL11.GL_RGBA8);
  }

  public static void beforeBlit() {
    if (phase == Phase.SAMPLING) sampleFrame();
  }

  private static void sampleFrame() {
    long now = System.nanoTime();
    if (previousFrame != 0) {
      if (count == INTERVALS.length) throw new AssertionError("Frame sample capacity exceeded");
      long interval = now - previousFrame;
      INTERVALS[count++] = interval;
      elapsedNanos += interval;
      if (elapsedNanos >= SAMPLE_NANOS) {
        phase = Phase.FINISHED;
      }
    }
    previousFrame = now;
  }
}
