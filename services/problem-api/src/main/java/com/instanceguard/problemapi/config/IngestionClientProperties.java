package com.instanceguard.problemapi.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.time.Duration;

/**
 * Ingestion instance-lookup client tuning (plan.md §7.4). Defaults: 1 s connect / 2 s read
 * timeouts, 3 total attempts with 200 ms exponential ×2 backoff and 20% jitter, and a 10-call
 * count-based circuit breaker opening at a 50% failure rate for 10 s with 3 half-open probes.
 *
 * @param baseUrl                              ingestion-service base URL
 * @param connectTimeout                       TCP connect timeout
 * @param readTimeout                          response read timeout
 * @param retryMaxAttempts                     total attempts including the first call
 * @param retryWaitDuration                    initial backoff between attempts
 * @param retryMultiplier                      exponential backoff multiplier
 * @param retryJitterFactor                    random jitter factor (0.0–1.0)
 * @param circuitBreakerSlidingWindowSize      count-based sliding window size
 * @param circuitBreakerMinimumCalls           minimum calls before the failure rate is evaluated
 * @param circuitBreakerFailureRateThreshold   failure rate percentage that opens the breaker
 * @param circuitBreakerOpenDuration           how long the breaker stays OPEN
 * @param circuitBreakerHalfOpenCalls          permitted probe calls in HALF_OPEN
 */
@ConfigurationProperties(prefix = "app.ingestion")
public record IngestionClientProperties(
        String baseUrl,
        Duration connectTimeout,
        Duration readTimeout,
        int retryMaxAttempts,
        Duration retryWaitDuration,
        double retryMultiplier,
        Double retryJitterFactor,
        int circuitBreakerSlidingWindowSize,
        int circuitBreakerMinimumCalls,
        float circuitBreakerFailureRateThreshold,
        Duration circuitBreakerOpenDuration,
        int circuitBreakerHalfOpenCalls
) {

    public IngestionClientProperties {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("app.ingestion.base-url (INGESTION_BASE_URL) must be set");
        }
        baseUrl = baseUrl.trim();
        while (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        URI uri;
        try {
            uri = URI.create(baseUrl);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("app.ingestion.base-url is not a valid URI", ex);
        }
        if (uri.getHost() == null || uri.getScheme() == null
                || !(uri.getScheme().equals("http") || uri.getScheme().equals("https"))) {
            throw new IllegalArgumentException("app.ingestion.base-url must be an absolute http(s) URL");
        }
        if (connectTimeout == null) {
            connectTimeout = Duration.ofSeconds(1);
        }
        if (readTimeout == null) {
            readTimeout = Duration.ofSeconds(2);
        }
        if (retryMaxAttempts == 0) {
            retryMaxAttempts = 3;
        }
        if (retryWaitDuration == null) {
            retryWaitDuration = Duration.ofMillis(200);
        }
        if (retryMultiplier == 0.0) {
            retryMultiplier = 2.0;
        }
        if (retryJitterFactor == null) {
            retryJitterFactor = 0.2;
        }
        if (circuitBreakerSlidingWindowSize == 0) {
            circuitBreakerSlidingWindowSize = 10;
        }
        if (circuitBreakerMinimumCalls == 0) {
            circuitBreakerMinimumCalls = circuitBreakerSlidingWindowSize;
        }
        if (circuitBreakerFailureRateThreshold == 0.0f) {
            circuitBreakerFailureRateThreshold = 50.0f;
        }
        if (circuitBreakerOpenDuration == null) {
            circuitBreakerOpenDuration = Duration.ofSeconds(10);
        }
        if (circuitBreakerHalfOpenCalls == 0) {
            circuitBreakerHalfOpenCalls = 3;
        }

        if (retryMaxAttempts < 1) {
            throw new IllegalArgumentException("app.ingestion.retry-max-attempts must be at least 1");
        }
        if (connectTimeout.isZero() || connectTimeout.isNegative() || readTimeout.isZero() || readTimeout.isNegative()) {
            throw new IllegalArgumentException("app.ingestion connect/read timeouts must be positive");
        }
        if (retryWaitDuration.isZero() || retryWaitDuration.isNegative()) {
            throw new IllegalArgumentException("app.ingestion.retry-wait-duration must be positive");
        }
        if (retryMultiplier < 1.0) {
            throw new IllegalArgumentException("app.ingestion.retry-multiplier must be at least 1.0");
        }
        if (retryJitterFactor < 0.0 || retryJitterFactor > 1.0) {
            throw new IllegalArgumentException("app.ingestion.retry-jitter-factor must be between 0 and 1");
        }
        if (circuitBreakerSlidingWindowSize < 1) {
            throw new IllegalArgumentException("app.ingestion.circuit-breaker-sliding-window-size must be at least 1");
        }
        if (circuitBreakerMinimumCalls < 1 || circuitBreakerMinimumCalls > circuitBreakerSlidingWindowSize) {
            throw new IllegalArgumentException(
                    "app.ingestion.circuit-breaker-minimum-calls must be between 1 and the sliding window size");
        }
        if (!(circuitBreakerFailureRateThreshold > 0.0f && circuitBreakerFailureRateThreshold <= 100.0f)) {
            throw new IllegalArgumentException(
                    "app.ingestion.circuit-breaker-failure-rate-threshold must be in (0, 100]");
        }
        if (circuitBreakerOpenDuration.isZero() || circuitBreakerOpenDuration.isNegative()) {
            throw new IllegalArgumentException("app.ingestion.circuit-breaker-open-duration must be positive");
        }
        if (circuitBreakerHalfOpenCalls < 1) {
            throw new IllegalArgumentException("app.ingestion.circuit-breaker-half-open-calls must be at least 1");
        }
    }
}
