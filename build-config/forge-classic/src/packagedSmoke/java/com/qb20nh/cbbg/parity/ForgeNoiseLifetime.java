package com.qb20nh.cbbg.parity;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.NullMarked;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;

/** Observes the textures the installed mod actually supplies to the dither shader. */
@NullMarked
public final class ForgeNoiseLifetime {
  public static final boolean ACTIVE =
      Boolean.getBoolean("cbbg.test.forge.commands")
          && Boolean.getBoolean("cbbg.test.forge.resourceLifetime");
  private static final int ORIGINAL_FRAMES = 8;
  private static final int REPLACEMENT_FRAMES = 16;
  private static final Set<Integer> seen = new LinkedHashSet<>();
  private static List<Integer> original = List.of();
  private static boolean replaced;

  private ForgeNoiseLifetime() {}

  public static void observe(int texture) {
    if (!original.contains(texture)) seen.add(texture);
  }

  static boolean canStart() {
    return !ACTIVE || seen.size() == ORIGINAL_FRAMES;
  }

  static void beginReplacement() {
    if (!ACTIVE) return;
    if (!canStart() || !seen.stream().allMatch(GL11::glIsTexture)) {
      throw new AssertionError("The original noise textures are not all live");
    }
    original = List.copyOf(seen);
    seen.clear();
    System.out.println("CBBG_FORGE_NOISE_TEXTURES original=" + original);
  }

  static boolean replacementReady() {
    if (!ACTIVE) return true;
    if (seen.size() < REPLACEMENT_FRAMES) return false;
    if (seen.size() != REPLACEMENT_FRAMES
        || !seen.stream().allMatch(GL11::glIsTexture)
        || original.stream().anyMatch(GL11::glIsTexture)) {
      throw new AssertionError("Expected sixteen live textures and release of all originals");
    }
    replaced = true;
    System.out.println("CBBG_FORGE_NOISE_TEXTURES replacement=" + seen);
    return true;
  }

  public static void afterShutdown() {
    long context = GLFW.glfwGetCurrentContext();
    if (context == 0 || context != Minecraft.getInstance().getWindow().getWindow()) {
      throw new AssertionError("Client OpenGL context ended before the shutdown observation");
    }
    if (!replaced
        || seen.size() != REPLACEMENT_FRAMES
        || seen.stream().anyMatch(GL11::glIsTexture)) {
      throw new AssertionError("Replacement noise textures survived the shutdown callback");
    }
    System.out.println("CBBG_FORGE_NOISE_TEXTURES shutdown=" + seen);
  }
}
