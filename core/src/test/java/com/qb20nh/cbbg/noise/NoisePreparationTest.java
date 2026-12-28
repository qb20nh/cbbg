package com.qb20nh.cbbg.noise;

import static org.junit.jupiter.api.Assertions.*;

import com.qb20nh.cbbg.api.NoiseVolume;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

@NullMarked
class NoisePreparationTest {
  @Test
  void releasingCompletedWorkPreservesItsResultAndRechecksTheCache() throws Exception {
    try (NoisePreparation preparation = new NoisePreparation()) {
      CompletableFuture<NoisePreparation.@Nullable Fields> first =
          preparation.prepare(4, 4, 2, 7, false, () -> false);
      NoisePreparation.Fields fields = Objects.requireNonNull(first.get(5, TimeUnit.SECONDS));
      preparation.release(first);
      AtomicInteger checks = new AtomicInteger();
      CompletableFuture<NoisePreparation.@Nullable Fields> cached =
          preparation.prepare(
              4,
              4,
              2,
              7,
              false,
              () -> {
                checks.incrementAndGet();
                return true;
              });
      assertNotSame(first, cached);
      assertNull(cached.get(5, TimeUnit.SECONDS));
      assertEquals(1, checks.get());
      assertSame(fields, first.join());
      preparation.release(first);
      assertSame(cached, preparation.prepare(4, 4, 2, 7, false, () -> false));
    }
  }

  @Test
  void releasedFieldsAreRegeneratedWhenTheirCacheIsMissing() throws Exception {
    try (NoisePreparation preparation = new NoisePreparation()) {
      CompletableFuture<NoisePreparation.@Nullable Fields> first =
          preparation.prepare(4, 4, 2, 7, false, () -> false);
      NoiseVolume expected = Objects.requireNonNull(first.get(5, TimeUnit.SECONDS)).volume();
      preparation.release(first);
      CompletableFuture<NoisePreparation.@Nullable Fields> retry =
          preparation.prepare(4, 4, 2, 7, false, () -> false);
      NoiseVolume actual = Objects.requireNonNull(retry.get(5, TimeUnit.SECONDS)).volume();
      assertNotSame(first, retry);
      for (int frame = 0; frame < expected.depth(); frame++) {
        assertArrayEquals(expected.frameRGBA(frame), actual.frameRGBA(frame));
      }
    }
  }

  @Test
  void releasingAnIncompleteRequestKeepsItAvailable() throws Exception {
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch finish = new CountDownLatch(1);
    try (NoisePreparation preparation = new NoisePreparation()) {
      CompletableFuture<NoisePreparation.@Nullable Fields> request =
          preparation.prepare(
              4,
              4,
              2,
              7,
              false,
              () -> {
                started.countDown();
                try {
                  finish.await();
                } catch (InterruptedException failure) {
                  Thread.currentThread().interrupt();
                }
                return true;
              });
      assertTrue(started.await(5, TimeUnit.SECONDS));
      preparation.release(request);
      assertSame(request, preparation.prepare(4, 4, 2, 7, false, () -> false));
      finish.countDown();
      assertNull(request.get(5, TimeUnit.SECONDS));
    } finally {
      finish.countDown();
    }
  }

  @Test
  void startupAndRendererReuseTheSameJob() throws Exception {
    AtomicInteger checks = new AtomicInteger();
    try (NoisePreparation preparation = new NoisePreparation()) {
      CompletableFuture<NoisePreparation.@Nullable Fields> first =
          preparation.prepare(
              8,
              4,
              2,
              42,
              false,
              () -> {
                checks.incrementAndGet();
                return false;
              });
      ExecutorService callers = Executors.newFixedThreadPool(4);
      try {
        List<Future<Boolean>> requests = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
          requests.add(
              callers.submit(
                  () -> {
                    assertSame(
                        first,
                        preparation.prepare(
                            8,
                            4,
                            2,
                            42,
                            false,
                            () -> {
                              fail("Duplicate cache check");
                              return false;
                            }));
                    return true;
                  }));
        }
        for (Future<Boolean> request : requests) {
          assertTrue(request.get(5, TimeUnit.SECONDS));
        }
        NoisePreparation.Fields fields = Objects.requireNonNull(first.get(5, TimeUnit.SECONDS));
        NoiseVolume expected = NoiseVolume.generate(8, 4, 2, 42);
        for (int frame = 0; frame < expected.depth(); frame++) {
          assertArrayEquals(expected.frameRGBA(frame), fields.volume().frameRGBA(frame));
        }
        assertSame(first, preparation.prepare(8, 4, 2, 42, false, () -> true));
        assertEquals(1, checks.get());
      } finally {
        callers.shutdownNow();
      }
    }
  }

  @Test
  void warmCacheSkipsMathAndForceRegenerates() throws Exception {
    try (NoisePreparation preparation = new NoisePreparation()) {
      CompletableFuture<NoisePreparation.@Nullable Fields> cached =
          preparation.prepare(8, 4, 2, 0, false, () -> true);
      assertNull(cached.get(5, TimeUnit.SECONDS));
      CompletableFuture<NoisePreparation.@Nullable Fields> forced =
          preparation.prepare(
              8,
              4,
              2,
              0,
              true,
              () -> {
                fail("Forced generation must skip the cache");
                return true;
              });
      assertNotSame(cached, forced);
      assertNotNull(forced.get(5, TimeUnit.SECONDS));
    }
  }

  @Test
  void changedSettingsInterruptTheOldJobAndUseTheNewSeed() throws Exception {
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch interrupted = new CountDownLatch(1);
    try (NoisePreparation preparation = new NoisePreparation()) {
      CompletableFuture<NoisePreparation.@Nullable Fields> old =
          preparation.prepare(
              8,
              4,
              2,
              0,
              false,
              () -> {
                started.countDown();
                try {
                  new CountDownLatch(1).await();
                } catch (InterruptedException e) {
                  interrupted.countDown();
                  Thread.currentThread().interrupt();
                }
                return false;
              });
      assertTrue(started.await(5, TimeUnit.SECONDS));
      CompletableFuture<NoisePreparation.@Nullable Fields> next =
          preparation.prepare(
              4,
              4,
              2,
              7,
              false,
              () -> {
                fail("Old cache cannot identify the new seed");
                return true;
              });
      assertTrue(interrupted.await(5, TimeUnit.SECONDS));
      assertTrue(old.isCancelled());
      assertTrue(preparation.matches(4, 4, 2, 7));
      assertFalse(preparation.matches(8, 4, 2, 0));
      NoiseVolume expected = NoiseVolume.generate(4, 4, 2, 7);
      NoiseVolume actual = Objects.requireNonNull(next.get(5, TimeUnit.SECONDS)).volume();
      for (int frame = 0; frame < expected.depth(); frame++) {
        assertArrayEquals(expected.frameRGBA(frame), actual.frameRGBA(frame));
      }
    }
  }

  @Test
  void failuresRemainAvailableUntilExplicitRetry() throws Exception {
    try (NoisePreparation preparation = new NoisePreparation()) {
      CompletableFuture<NoisePreparation.@Nullable Fields> failed =
          preparation.prepare(
              8,
              4,
              2,
              0,
              false,
              () -> {
                throw new IllegalStateException("cache unavailable");
              });
      ExecutionException failure =
          assertThrows(ExecutionException.class, () -> failed.get(5, TimeUnit.SECONDS));
      assertEquals("cache unavailable", Objects.requireNonNull(failure.getCause()).getMessage());
      assertSame(failed, preparation.prepare(8, 4, 2, 0, false, () -> false));
      assertNotNull(preparation.prepare(8, 4, 2, 0, true, () -> false).get(5, TimeUnit.SECONDS));
    }
  }
}
