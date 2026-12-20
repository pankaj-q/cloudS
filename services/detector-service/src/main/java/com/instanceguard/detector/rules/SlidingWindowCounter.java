package com.instanceguard.detector.rules;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory sliding-window frequency counter keyed by an arbitrary string.
 *
 * <p>A window is the half-open interval {@code (eventTime - window, eventTime]}: an observation
 * exactly {@code window} old is already outside, one 59 s old is inside. Observed timestamps are
 * pruned per key as new events arrive; {@link #evictExpired(Instant)} (called periodically) and
 * {@link #trimToMaxKeys()} reclaim idle keys so the map cannot grow without bound.
 *
 * <p>Thread-safe: updates for one key are serialized on that key's deque, and the backing map is
 * concurrent. State is deliberately process-local; a restart resets windows (documented in
 * plan.md §14) while event-id deduplication prevents replay inflation.
 */
public final class SlidingWindowCounter {

    private final long windowMillis;
    private final int maxKeys;
    private final ConcurrentHashMap<String, ArrayDeque<Long>> windows = new ConcurrentHashMap<>();

    public SlidingWindowCounter(Duration window, int maxKeys) {
        if (window == null || window.isZero() || window.isNegative()) {
            throw new IllegalArgumentException("window must be positive");
        }
        if (maxKeys < 1) {
            throw new IllegalArgumentException("maxKeys must be at least 1");
        }
        this.windowMillis = window.toMillis();
        this.maxKeys = maxKeys;
    }

    /**
     * Records an observation at {@code eventTime} and returns the number of observations for the
     * same key inside {@code (eventTime - window, eventTime]} including this one.
     */
    public int recordAndCount(String key, Instant eventTime) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(eventTime, "eventTime");
        long now = eventTime.toEpochMilli();
        long cutoff = now - windowMillis;

        ArrayDeque<Long> observations = windows.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        int count;
        synchronized (observations) {
            observations.removeIf(ts -> ts <= cutoff);
            observations.addLast(now);
            count = 0;
            for (Long ts : observations) {
                // Out-of-order deliveries can contain timestamps later than this event; they
                // belong to a later window, not this one.
                if (ts <= now) {
                    count++;
                }
            }
        }

        if (windows.size() > maxKeys) {
            evictExpired(Instant.ofEpochMilli(now));
            trimToMaxKeys();
        }
        return count;
    }

    /**
     * Drops observations older than the window relative to {@code reference} and removes keys
     * left empty.
     *
     * @return number of keys removed
     */
    public int evictExpired(Instant reference) {
        Objects.requireNonNull(reference, "reference");
        long cutoff = reference.toEpochMilli() - windowMillis;
        int removedKeys = 0;
        for (Map.Entry<String, ArrayDeque<Long>> entry : windows.entrySet()) {
            ArrayDeque<Long> observations = entry.getValue();
            synchronized (observations) {
                observations.removeIf(ts -> ts <= cutoff);
                if (observations.isEmpty() && windows.remove(entry.getKey(), observations)) {
                    removedKeys++;
                }
            }
        }
        return removedKeys;
    }

    /** Number of keys currently tracked (keys whose windows may be empty only transiently). */
    public int activeKeys() {
        return windows.size();
    }

    /** Best-effort bound enforcement; concurrent inserts may briefly exceed the cap. */
    private void trimToMaxKeys() {
        Iterator<Map.Entry<String, ArrayDeque<Long>>> iterator = windows.entrySet().iterator();
        while (windows.size() > maxKeys && iterator.hasNext()) {
            iterator.next();
            iterator.remove();
        }
    }
}
