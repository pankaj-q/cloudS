package com.instanceguard.ingestion.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Outbox relay tuning.
 *
 * @param confirmTimeout how long the relay waits for a RabbitMQ publisher confirm before treating
 *                       the publish as failed and retrying on a later tick
 * @param batchSize      maximum unpublished events claimed per relay tick
 */
@ConfigurationProperties(prefix = "app.outbox")
public record OutboxProperties(Duration confirmTimeout, Integer batchSize) {

    public OutboxProperties {
        if (confirmTimeout == null) {
            confirmTimeout = Duration.ofSeconds(2);
        }
        if (batchSize == null) {
            batchSize = 20;
        }
        if (confirmTimeout.isNegative() || confirmTimeout.isZero()) {
            throw new IllegalArgumentException("app.outbox.confirm-timeout must be positive");
        }
        if (batchSize < 1 || batchSize > 500) {
            throw new IllegalArgumentException("app.outbox.batch-size must be between 1 and 500");
        }
    }
}
