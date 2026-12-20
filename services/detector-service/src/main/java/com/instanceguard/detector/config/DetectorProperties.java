package com.instanceguard.detector.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Detector tuning. Defaults match the documented behaviour (plan.md §7): brute-force threshold
 * 5 within a 60 s sliding window, critical escalation at 20, and three total delivery attempts
 * with 500 ms exponential backoff (×2).
 *
 * @param bruteForceWindow          sliding window for failed SSH attempts from one source IP
 * @param bruteForceThreshold       failures within the window that raise a problem
 * @param bruteForceCriticalThreshold failures within the window that escalate it to CRITICAL
 * @param bruteForceMaxKeys         cap on distinct (instance, source IP) windows held in memory
 * @param retryMaxAttempts          total delivery attempts for transient failures (initial + retries)
 * @param retryInitialInterval      first retry delay
 * @param retryMultiplier           exponential backoff multiplier
 * @param retryMaxDelay             cap on a single retry delay
 */
@ConfigurationProperties(prefix = "app.detector")
public record DetectorProperties(
        Duration bruteForceWindow,
        Integer bruteForceThreshold,
        Integer bruteForceCriticalThreshold,
        Integer bruteForceMaxKeys,
        Integer retryMaxAttempts,
        Duration retryInitialInterval,
        Double retryMultiplier,
        Duration retryMaxDelay
) {

    public DetectorProperties {
        if (bruteForceWindow == null) {
            bruteForceWindow = Duration.ofSeconds(60);
        }
        if (bruteForceThreshold == null) {
            bruteForceThreshold = 5;
        }
        if (bruteForceCriticalThreshold == null) {
            bruteForceCriticalThreshold = 20;
        }
        if (bruteForceMaxKeys == null) {
            bruteForceMaxKeys = 50_000;
        }
        if (retryMaxAttempts == null) {
            retryMaxAttempts = 3;
        }
        if (retryInitialInterval == null) {
            retryInitialInterval = Duration.ofMillis(500);
        }
        if (retryMultiplier == null) {
            retryMultiplier = 2.0;
        }
        if (retryMaxDelay == null) {
            retryMaxDelay = Duration.ofSeconds(2);
        }

        if (bruteForceWindow.isZero() || bruteForceWindow.isNegative()) {
            throw new IllegalArgumentException("app.detector.brute-force-window must be positive");
        }
        if (bruteForceThreshold < 1) {
            throw new IllegalArgumentException("app.detector.brute-force-threshold must be at least 1");
        }
        if (bruteForceCriticalThreshold < bruteForceThreshold) {
            throw new IllegalArgumentException(
                    "app.detector.brute-force-critical-threshold must be >= brute-force-threshold");
        }
        if (bruteForceMaxKeys < 1) {
            throw new IllegalArgumentException("app.detector.brute-force-max-keys must be at least 1");
        }
        if (retryMaxAttempts < 1) {
            throw new IllegalArgumentException("app.detector.retry-max-attempts must be at least 1");
        }
        if (retryInitialInterval.isZero() || retryInitialInterval.isNegative()) {
            throw new IllegalArgumentException("app.detector.retry-initial-interval must be positive");
        }
        if (retryMultiplier < 1.0) {
            throw new IllegalArgumentException("app.detector.retry-multiplier must be at least 1.0");
        }
        if (retryMaxDelay.isZero() || retryMaxDelay.isNegative()) {
            throw new IllegalArgumentException("app.detector.retry-max-delay must be positive");
        }
    }

    /** All-default configuration, convenient for unit tests. */
    public static DetectorProperties defaults() {
        return new DetectorProperties(null, null, null, null, null, null, null, null);
    }
}
