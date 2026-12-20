package com.instanceguard.ingestion.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Request bounds for incoming events.
 *
 * @param maxFutureSkew         how far ahead of server time {@code occurredAt} may be (clock skew tolerance)
 * @param maxEventAge           how old {@code occurredAt} may be before the event is rejected
 * @param maxRequestBodyBytes   largest HTTP body accepted; larger bodies are rejected with 413
 */
@ConfigurationProperties(prefix = "app.ingestion")
public record IngestionProperties(Duration maxFutureSkew, Duration maxEventAge, Long maxRequestBodyBytes) {

    public IngestionProperties {
        if (maxFutureSkew == null) {
            maxFutureSkew = Duration.ofMinutes(5);
        }
        if (maxEventAge == null) {
            maxEventAge = Duration.ofDays(30);
        }
        if (maxRequestBodyBytes == null) {
            maxRequestBodyBytes = 1_048_576L;
        }
        if (maxFutureSkew.isNegative() || maxEventAge.isNegative() || maxEventAge.isZero()) {
            throw new IllegalArgumentException("app.ingestion skew/age bounds must be positive");
        }
        if (maxRequestBodyBytes < 1024) {
            throw new IllegalArgumentException("app.ingestion.max-request-body-bytes must be at least 1024");
        }
    }

    /** Convenience factory for tests that only care about time bounds. */
    public static IngestionProperties of(Duration maxFutureSkew, Duration maxEventAge) {
        return new IngestionProperties(maxFutureSkew, maxEventAge, null);
    }
}
