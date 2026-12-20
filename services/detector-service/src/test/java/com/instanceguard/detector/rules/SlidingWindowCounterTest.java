package com.instanceguard.detector.rules;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SlidingWindowCounterTest {

    private static final Instant T0 = Instant.parse("2026-12-20T10:00:00Z");

    @Test
    void countsObservationsInsideTheWindowAndExcludesTheExactBoundary() {
        SlidingWindowCounter counter = new SlidingWindowCounter(Duration.ofSeconds(60), 100);

        assertThat(counter.recordAndCount("k", T0)).isEqualTo(1);
        assertThat(counter.recordAndCount("k", T0.plusSeconds(30))).isEqualTo(2);
        assertThat(counter.recordAndCount("k", T0.plusSeconds(59))).isEqualTo(3);
        // Exactly 60 s after T0, the T0 observation has left the half-open window (t-60s, t].
        assertThat(counter.recordAndCount("k", T0.plusSeconds(60))).isEqualTo(3);
        // One millisecond later even the observation at T0+59s? No: T0+59 is still 59.999 s old.
        assertThat(counter.recordAndCount("k", T0.plusSeconds(60).plusMillis(1))).isEqualTo(4);
    }

    @Test
    void keysAreIndependent() {
        SlidingWindowCounter counter = new SlidingWindowCounter(Duration.ofSeconds(60), 100);
        for (int i = 0; i < 5; i++) {
            counter.recordAndCount("a", T0.plusSeconds(i));
        }
        assertThat(counter.recordAndCount("a", T0.plusSeconds(5))).isEqualTo(6);
        assertThat(counter.recordAndCount("b", T0.plusSeconds(5))).isEqualTo(1);
        assertThat(counter.activeKeys()).isEqualTo(2);
    }

    @Test
    void evictExpiredRemovesOnlyIdleWindows() {
        SlidingWindowCounter counter = new SlidingWindowCounter(Duration.ofSeconds(60), 100);
        counter.recordAndCount("idle", T0);
        counter.recordAndCount("active", T0.plusSeconds(30));

        assertThat(counter.evictExpired(T0.plusSeconds(61))).isEqualTo(1);
        assertThat(counter.activeKeys()).isEqualTo(1);

        assertThat(counter.evictExpired(T0.plusSeconds(91))).isEqualTo(1);
        assertThat(counter.activeKeys()).isZero();
    }

    @Test
    void capsTheNumberOfTrackedKeys() {
        SlidingWindowCounter counter = new SlidingWindowCounter(Duration.ofSeconds(60), 2);
        counter.recordAndCount("a", T0);
        counter.recordAndCount("b", T0);
        counter.recordAndCount("c", T0);

        assertThat(counter.activeKeys()).isLessThanOrEqualTo(2);

        counter.recordAndCount("d", T0.plusSeconds(1));
        assertThat(counter.activeKeys()).isLessThanOrEqualTo(2);
    }

    @Test
    void evictExpiredDoesNotCountObservationsFromTheFutureOfAnOutOfOrderEvent() {
        SlidingWindowCounter counter = new SlidingWindowCounter(Duration.ofSeconds(60), 100);
        assertThat(counter.recordAndCount("k", T0.plusSeconds(10))).isEqualTo(1);
        // An older event arrives late; the newer observation is outside its look-back window.
        assertThat(counter.recordAndCount("k", T0.plusSeconds(5))).isEqualTo(1);
        // A subsequent newer event sees both earlier observations.
        assertThat(counter.recordAndCount("k", T0.plusSeconds(11))).isEqualTo(3);
    }

    @Test
    void concurrentUpdatesToTheSameKeyDoNotLoseObservations() throws Exception {
        SlidingWindowCounter counter = new SlidingWindowCounter(Duration.ofSeconds(60), 100);
        int threads = 8;
        int perThread = 200;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger maxObserved = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int t = 0; t < threads; t++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    for (int i = 0; i < perThread; i++) {
                        int count = counter.recordAndCount("shared", T0);
                        maxObserved.accumulateAndGet(count, Math::max);
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }
        assertThat(maxObserved.get()).isEqualTo(threads * perThread);
        assertThat(counter.recordAndCount("shared", T0)).isEqualTo(threads * perThread + 1);
    }

    @Test
    void rejectsInvalidConfiguration() {
        assertThatThrownBy(() -> new SlidingWindowCounter(Duration.ZERO, 10))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SlidingWindowCounter(Duration.ofSeconds(1), 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
