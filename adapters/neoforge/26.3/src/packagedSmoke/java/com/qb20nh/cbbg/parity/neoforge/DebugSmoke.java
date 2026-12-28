package com.qb20nh.cbbg.parity.neoforge;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import com.qb20nh.cbbg.gametest.ReleaseDebugState;
import java.util.Objects;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.debug.DebugEntryNoop;
import net.minecraft.client.gui.components.debug.DebugScreenEntries;
import net.minecraft.client.gui.components.debug.DebugScreenEntryStatus;
import net.minecraft.client.gui.components.debug.DebugScreenProfile;
import net.minecraft.resources.Identifier;
import net.neoforged.neoforge.client.event.RegisterDebugEntriesEvent;
import org.jspecify.annotations.NullMarked;
import org.slf4j.Logger;

/** Reads the public debug entry and compares its output with the live renderer. */
@NullMarked
final class DebugSmoke {
  private static final Logger LOGGER = LogUtils.getLogger();
  private static final Identifier ID = Identifier.fromNamespaceAndPath("cbbg", "cbbg");
  private static final Identifier PROBE =
      Identifier.fromNamespaceAndPath("cbbg_neoforge_parity", "probe");
  private static final Pattern NOISE = Pattern.compile(" stbn=(\\d+)/(\\d+)");
  private static final Pattern GL_FRAMEBUFFER = Pattern.compile(" fb=(SRGB|LIN) srgb=[01]");

  private DebugSmoke() {}

  static void registerProbe(RegisterDebugEntriesEvent event) {
    event.register(PROBE, new DebugEntryNoop());
    event.includeInProfile(PROBE, DebugScreenProfile.DEFAULT, DebugScreenEntryStatus.IN_OVERLAY);
    event.includeInProfile(
        PROBE, DebugScreenProfile.PERFORMANCE, DebugScreenEntryStatus.IN_OVERLAY);
  }

  static void checkProfiles() {
    if (DebugScreenEntries.PROFILES.isEmpty()
        || DebugScreenEntries.PROFILES.values().stream()
            .anyMatch(profile -> profile.get(ID) != DebugScreenEntryStatus.IN_OVERLAY)) {
      throw new AssertionError("CBBG is absent from a default debug profile");
    }
    if (DebugScreenEntries.PROFILES.values().stream()
        .anyMatch(profile -> profile.get(PROBE) != DebugScreenEntryStatus.IN_OVERLAY)) {
      throw new AssertionError("CBBG prevented another mod from updating the debug profiles");
    }
  }

  static void check(Minecraft client, String mode, boolean failed) {
    var lines = ReleaseDebugState.read(client);
    String state =
        "cbbg: mode=" + mode + " (user=" + mode + ") iris=0 dis=" + (failed ? 1 : 0) + " sulkan=0";
    if (lines.size() != 2 || !lines.getFirst().equals(state)) {
      throw new AssertionError("Incorrect CBBG debug mode: " + lines);
    }
    verifyRenderer(client, lines.getLast());
    verifyNoise(lines.getLast(), failed || mode.equals("DISABLED") ? 0 : 64);
    LOGGER.info(
        "CBBG_SMOKE_DEBUG_{}_OK {} | {}", failed ? "SHADER_FAILED" : mode, state, lines.getLast());
  }

  private static void verifyRenderer(Minecraft client, String line) {
    String backend = RenderSystem.getDevice().getDeviceInfo().backendName();
    String main = Objects.requireNonNull(PackagedSmoke.format(client)).name();
    String lightmap = client.gameRenderer.levelLightmap().texture().getFormat().name();
    String prefix = "cbbg: main=" + main + " lm=" + lightmap + " backend=" + backend;
    boolean framebuffer =
        backend.equalsIgnoreCase("opengl")
            ? GL_FRAMEBUFFER.matcher(line).find()
            : line.contains(" fb=n/a srgb=n/a");
    if (!line.startsWith(prefix) || !framebuffer) {
      throw new AssertionError("Incorrect renderer debug state: " + line);
    }
  }

  private static void verifyNoise(String line, int expectedCount) {
    var match = NOISE.matcher(line);
    if (!match.find()) {
      throw new AssertionError("Missing debug noise state: " + line);
    }
    int frame = Integer.parseInt(Objects.requireNonNull(match.group(1)));
    int count = Integer.parseInt(Objects.requireNonNull(match.group(2)));
    if (count != expectedCount || frame >= Math.max(count, 1)) {
      throw new AssertionError("Incorrect debug noise state: " + line);
    }
  }
}
