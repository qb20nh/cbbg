package com.qb20nh.cbbg.render;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.jspecify.annotations.Nullable;

/** CPU work is serialized; public methods and GPU uploads belong to the render thread. */
public final class Gl2NoisePreparation implements AutoCloseable {
  private final Path directory;
  private final ExecutorService worker =
      Executors.newSingleThreadExecutor(
          task -> {
            Thread thread = new Thread(task, "cbbg-legacy-noise");
            thread.setDaemon(true);
            return thread;
          });
  private @Nullable Future<BufferedImage[]> pending;
  private @Nullable Gl2NoiseTextures textures;
  private int requestedSize;
  private boolean failed;

  /** Creates a preparation worker whose outputs and cache writes belong to the given directory. */
  public Gl2NoisePreparation(Path directory) {
    this.directory = directory;
  }

  /** Requests the current frames, reusing a verified cache if one exists. */
  public void request(int size, int depth, long seed) {
    request(size, depth, seed, false);
  }

  /** Supersedes the pending request and optionally bypasses cached frames. */
  public void request(int size, int depth, long seed, boolean regenerate) {
    if (pending != null) pending.cancel(true);
    requestedSize = size;
    failed = false;
    pending =
        worker.submit(
            () ->
                regenerate
                    ? Gl2NoiseImages.generate(directory, size, depth, seed)
                    : Gl2NoiseImages.loadOrGenerate(directory, size, depth, seed));
  }

  /** Consumes a finished request and uploads replacement textures on the render thread. */
  public void tick() {
    tick(true);
  }

  /** A disabled renderer may finish an explicit cache regeneration without uploading textures. */
  public boolean tick(boolean upload) {
    if (pending == null || !pending.isDone()) return false;
    try {
      BufferedImage[] images = pending.get();
      if (upload) {
        Gl2NoiseTextures loaded = Gl2NoiseTextures.upload(images, requestedSize);
        if (textures != null) textures.close();
        textures = loaded;
      }
      return true;
    } catch (Exception failure) {
      if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
      failed = true;
      Logger.getLogger("cbbg").log(Level.WARNING, "Legacy STBN preparation failed", failure);
      return false;
    } finally {
      pending = null;
    }
  }

  /** Reports whether the latest request has completed without failure and has live textures. */
  public boolean isReady() {
    return textures != null && pending == null && !failed;
  }

  /** Reports a failed preparation or upload until the next request or release. */
  public boolean hasFailed() {
    return failed;
  }

  /** Returns the current GPU batch, or {@code null} if no batch has been uploaded. */
  public @Nullable Gl2NoiseTextures textures() {
    return textures;
  }

  /** Cancels pending preparation and releases textures while retaining the worker for reuse. */
  public void release() {
    if (pending != null) pending.cancel(true);
    pending = null;
    if (textures != null) textures.close();
    textures = null;
    failed = false;
  }

  /** Releases textures and shuts down the preparation worker. */
  @Override
  public void close() {
    release();
    worker.shutdownNow();
  }
}
