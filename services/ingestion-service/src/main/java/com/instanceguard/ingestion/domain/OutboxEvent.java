package com.instanceguard.ingestion.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * An unpublished row from {@code ingestion.events}, ready to be sent to RabbitMQ verbatim.
 *
 * @param eventJson canonical JSON of the validated {@code SecurityEvent} envelope
 */
public record OutboxEvent(
        UUID eventId,
        String instanceId,
        String eventType,
        int schemaVersion,
        Instant occurredAt,
        String eventJson,
        int publishAttempts
) {
}
