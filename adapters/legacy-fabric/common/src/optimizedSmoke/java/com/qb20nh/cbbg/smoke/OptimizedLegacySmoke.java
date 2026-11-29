package com.qb20nh.cbbg.smoke;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.Framebuffer;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.world.GameMode;
import net.minecraft.world.level.LevelGeneratorType;
import net.minecraft.world.level.LevelInfo;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

/** Checks the installed release through the game's user-facing commands and presented output. */
public final class OptimizedLegacySmoke {
  private static final int SAMPLE = 16;
  private static final int RED = 64;
  private static final int GREEN = 128;
  private static final int BLUE = 192;
  private static final int DIVIDER_DITHER_TOLERANCE = 4;
  private static final ByteBuffer PIXELS = BufferUtils.createByteBuffer(SAMPLE * SAMPLE * 4);
  private static final OptimizedLegacySmoke SMOKE = new OptimizedLegacySmoke();
  private final Map<String, Object> results = new LinkedHashMap<>();
  private boolean startedWorld;
  private Phase phase;
  private long phaseStarted;
  private PresentedFrame presented;

  private OptimizedLegacySmoke() {}

  private enum Phase {
    DISABLED,
    ENABLED,
    DEMO,
    RELOADED_DEMO,
    RESTORED
  }

  public static void tick() throws IOException {
    SMOKE.advance();
  }

  private void advance() throws IOException {
    MinecraftClient client = MinecraftClient.getInstance();
    if (!startedWorld && client.currentScreen instanceof TitleScreen) {
      startedWorld = true;
      client.startIntegratedServer(
          "cbbg-smoke-world",
          "CBBG smoke world",
          new LevelInfo(1234, GameMode.CREATIVE, false, false, LevelGeneratorType.FLAT));
    }
    if (client.world == null || client.currentScreen != null || !client.isInSingleplayer()) return;
    if (phase == null) {
      CommandRoutingParity.send("/cbbg mode set disabled");
      begin(Phase.DISABLED);
      return;
    }
    if (presented == null || !presented.matches(phase)) {
      if (System.nanoTime() - phaseStarted > 30_000_000_000L) {
        throw new AssertionError("No matching presented output for " + phase + ": " + presented);
      }
      return;
    }
    results.put(phase.name(), presented);
    finishPhase(client);
  }

  private void finishPhase(MinecraftClient client) throws IOException {
    switch (phase) {
      case DISABLED:
        CommandRoutingParity.send("/cbbg format set rgba16f");
        CommandRoutingParity.send("/cbbg mode set enabled");
        begin(Phase.ENABLED);
        break;
      case ENABLED:
        CommandRoutingParity.send("/cbbg mode set demo");
        begin(Phase.DEMO);
        break;
      case DEMO:
        client.reloadResources();
        begin(Phase.RELOADED_DEMO);
        break;
      case RELOADED_DEMO:
        CommandRoutingParity.send("/cbbg mode set disabled");
        begin(Phase.RESTORED);
        break;
      case RESTORED:
        persistReport();
        client.scheduleStop();
        break;
      default:
        throw new AssertionError(phase);
    }
  }

  private void begin(Phase next) {
    phase = next;
    phaseStarted = System.nanoTime();
    presented = null;
  }

  private void persistReport() throws IOException {
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("passed", true);
    result.put("renderer", GL11.glGetString(GL11.GL_RENDERER));
    result.put("javaVersion", System.getProperty("java.version"));
    result.put("phases", results);
    Files.write(
        Paths.get(System.getProperty("cbbg.test.optimizedReport")),
        (new Gson().toJson(result) + "\n").getBytes(StandardCharsets.UTF_8));
  }

  public static boolean observes(Framebuffer target) {
    return SMOKE.phase != null && target == MinecraftClient.getInstance().getFramebuffer();
  }

  public static void paint(Framebuffer target) {
    int binding = GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING);
    GL11.glPushAttrib(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_SCISSOR_BIT);
    try {
      target.bind(false);
      GL11.glDisable(GL11.GL_SCISSOR_TEST);
      GL11.glColorMask(true, true, true, true);
      GL11.glClearColor(RED / 255f, GREEN / 255f, BLUE / 255f, 1f);
      GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
    } finally {
      GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, binding);
      GL11.glPopAttrib();
    }
  }

  public static void sample(Framebuffer target, int width, int height) {
    int texture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
    int format;
    try {
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, target.colorAttachment);
      format = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT);
    } finally {
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
    }
    int y = height / 2;
    int left = changedPixels(width / 4, y);
    int right = changedPixels(width * 3 / 4, y);
    PIXELS.clear();
    GL11.glReadPixels(width / 2, y, 1, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, PIXELS);
    // The shader inverts the already-dithered RGB at the divider.
    boolean divider =
        inverted(channel(0), RED) && inverted(channel(1), GREEN) && inverted(channel(2), BLUE);
    SMOKE.presented = new PresentedFrame(format, left, right, divider);
  }

  private static int changedPixels(int x, int y) {
    PIXELS.clear();
    GL11.glReadPixels(x, y, SAMPLE, SAMPLE, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, PIXELS);
    int changed = 0;
    for (int offset = 0; offset < SAMPLE * SAMPLE * 4; offset += 4) {
      if (channel(offset) != RED || channel(offset + 1) != GREEN || channel(offset + 2) != BLUE)
        changed++;
    }
    return changed;
  }

  private static int channel(int offset) {
    return PIXELS.get(offset) & 0xff;
  }

  private static boolean inverted(int channel, int source) {
    return Math.abs(channel - (255 - source)) <= DIVIDER_DITHER_TOLERANCE;
  }

  private static final class PresentedFrame {
    private final int format;
    private final int leftChangedPixels;
    private final int rightChangedPixels;
    private final boolean invertedDivider;

    PresentedFrame(
        int format, int leftChangedPixels, int rightChangedPixels, boolean invertedDivider) {
      this.format = format;
      this.leftChangedPixels = leftChangedPixels;
      this.rightChangedPixels = rightChangedPixels;
      this.invertedDivider = invertedDivider;
    }

    boolean matches(Phase expected) {
      switch (expected) {
        case DISABLED:
        case RESTORED:
          return format == GL11.GL_RGBA8 && leftChangedPixels == 0 && rightChangedPixels == 0;
        case ENABLED:
          return format == GL30.GL_RGBA16F && leftChangedPixels > 0 && rightChangedPixels > 0;
        default:
          return format == GL30.GL_RGBA16F
              && leftChangedPixels == 0
              && rightChangedPixels > 0
              && invertedDivider;
      }
    }

    @Override
    public String toString() {
      return new Gson().toJson(this);
    }
  }
}
