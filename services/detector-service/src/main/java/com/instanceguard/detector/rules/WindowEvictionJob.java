package com.instanceguard.detector.rules;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

/** Periodic sweep that drops expired sliding-window keys so idle source IPs do not linger. */
@Component
public class WindowEvictionJob {

    private static final Logger log = LoggerFactory.getLogger(WindowEvictionJob.class);

    private final SlidingWindowCounter counter;
    private final Clock clock;

    public WindowEvictionJob(SlidingWindowCounter counter, Clock clock) {
        this.counter = counter;
        this.clock = clock;
    }

    @Scheduled(
            fixedDelayString = "${app.detector.window-eviction-interval:60s}",
            initialDelayString = "${app.detector.window-eviction-initial-delay:60s}")
    public void evictExpiredWindows() {
        int removed = counter.evictExpired(clock.instant());
        if (removed > 0) {
            log.debug("Evicted {} expired brute-force windows; {} active", removed, counter.activeKeys());
        }
    }
}
