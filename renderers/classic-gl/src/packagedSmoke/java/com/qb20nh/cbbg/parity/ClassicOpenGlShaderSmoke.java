package com.qb20nh.cbbg.parity;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/** Reloads an invalid dither fragment, then restores the packaged shader in the same world. */
@NullMarked
final class ClassicOpenGlShaderSmoke {
  private static final String BROKEN = "file/cbbg-test-broken-shader";

  private enum Stage {
    BEFORE,
    BROKEN,
    RESTORED
  }

  private final List<String> originalPacks;
  private final LongSupplier presentations;
  private Stage stage = Stage.BEFORE;
  private @Nullable CompletableFuture<Void> reload;
  private long readyAt = -1;
  private long baseline;

  ClassicOpenGlShaderSmoke(Minecraft client, LongSupplier presentations) {
    this.presentations = presentations;
    var packs = client.getResourcePackRepository();
    packs.reload();
    originalPacks = List.copyOf(packs.getSelectedIds());
    if (!packs.getAvailableIds().contains(BROKEN) || originalPacks.contains(BROKEN)) {
      throw new AssertionError("Missing or already active broken OpenGL shader resource pack");
    }
  }

  boolean tick(Minecraft client) throws Exception {
    if ((reload != null && !reload.isDone())
        || client.getOverlay() != null
        || client.player == null
        || client.level == null
        || client.screen != null) return false;
    if (reload != null) reload.join();
    var packs = client.getResourcePackRepository();
    if (packs.getSelectedIds().contains(BROKEN) != (stage == Stage.BROKEN)) {
      throw new AssertionError("The broken shader resource pack was discarded before fallback");
    }
    long swaps = ClassicWindowCapture.swapCount();
    long count = presentations.getAsLong();
    if (readyAt < 0) {
      readyAt = swaps + 8;
      baseline = count;
      return false;
    }
    long draws = count - baseline;
    if (swaps < readyAt || !hasExpectedDraws(draws)) return false;
    ClassicOpenGlLifecycle.checkTarget(client);
    String name = stage.name().toLowerCase(Locale.ROOT);
    try (var image = Screenshot.takeScreenshot(client.getMainRenderTarget())) {
      image.writeToFile(Path.of(client.gameDirectory.getPath(), "opengl-shader-" + name + ".png"));
    }
    System.out.println("CBBG_CLASSIC_OPENGL_SHADER stage=" + name + " draws=" + draws);
    if (stage == Stage.RESTORED) return true;
    if (stage == Stage.BEFORE) {
      var selected = new ArrayList<>(originalPacks);
      selected.add(BROKEN);
      packs.setSelected(selected);
      stage = Stage.BROKEN;
    } else {
      packs.setSelected(originalPacks);
      stage = Stage.RESTORED;
    }
    reload = client.reloadResourcePacks();
    readyAt = -1;
    return false;
  }

  private boolean hasExpectedDraws(long draws) {
    if (stage != Stage.BROKEN) return draws >= 6;
    if (draws != 0) {
      throw new AssertionError("Unexpected dither draws during " + stage + ": " + draws);
    }
    return true;
  }
}
