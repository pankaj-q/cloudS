package com.instanceguard.ingestion.persistence;

import com.instanceguard.contracts.event.SecurityEvent;
import com.instanceguard.ingestion.domain.OutboxEvent;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

/**
 * The {@code ingestion.events} table is both the raw event store and the transactional outbox.
 * All SQL here is small and explicit; JSONB is written via {@code CAST(... AS jsonb)} so the
 * database validates it.
 */
@Repository
public class EventRepository {

    private final JdbcClient jdbcClient;

    public EventRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * Stores the event unless its {@code eventId} was already received.
     *
     * @return {@code true} if this call inserted the event, {@code false} for a duplicate
     */
    public boolean insertIfAbsent(SecurityEvent event, String eventJson, Instant receivedAt) {
        int rows = jdbcClient.sql("""
                        INSERT INTO ingestion.events
                            (event_id, instance_id, event_type, schema_version, occurred_at, received_at, event)
                        VALUES (:eventId, :instanceId, :eventType, :schemaVersion, :occurredAt, :receivedAt,
                                CAST(:eventJson AS jsonb))
                        ON CONFLICT (event_id) DO NOTHING
                        """)
                .param("eventId", event.eventId())
                .param("instanceId", event.instanceId())
                .param("eventType", event.type().name())
                .param("schemaVersion", event.schemaVersion())
                .param("occurredAt", OffsetDateTime.ofInstant(event.occurredAt(), ZoneOffset.UTC))
                .param("receivedAt", OffsetDateTime.ofInstant(receivedAt, ZoneOffset.UTC))
                .param("eventJson", eventJson)
                .update();
        return rows == 1;
    }

    /**
     * Claims up to {@code limit} unpublished events for relay. Must be called inside a transaction:
     * the row locks live until the transaction ends, and {@code SKIP LOCKED} keeps concurrent
     * relays from blocking each other.
     */
    public List<OutboxEvent> claimUnpublished(int limit) {
        return jdbcClient.sql("""
                        SELECT event_id, instance_id, event_type, schema_version, occurred_at,
                               event AS event_json, publish_attempts
                        FROM ingestion.events
                        WHERE published_at IS NULL
                        ORDER BY received_at
                        LIMIT :limit
                        FOR UPDATE SKIP LOCKED
                        """)
                .param("limit", limit)
                .query((rs, rowNum) -> new OutboxEvent(
                        rs.getObject("event_id", UUID.class),
                        rs.getString("instance_id"),
                        rs.getString("event_type"),
                        rs.getInt("schema_version"),
                        rs.getObject("occurred_at", OffsetDateTime.class).toInstant(),
                        rs.getString("event_json"),
                        rs.getInt("publish_attempts")))
                .list();
    }

    public int markPublished(UUID eventId, Instant publishedAt) {
        return jdbcClient.sql("""
                        UPDATE ingestion.events
                        SET published_at = :publishedAt
                        WHERE event_id = :eventId AND published_at IS NULL
                        """)
                .param("publishedAt", OffsetDateTime.ofInstant(publishedAt, ZoneOffset.UTC))
                .param("eventId", eventId)
                .update();
    }

    public int recordPublishFailure(UUID eventId) {
        return jdbcClient.sql("""
                        UPDATE ingestion.events
                        SET publish_attempts = publish_attempts + 1
                        WHERE event_id = :eventId AND published_at IS NULL
                        """)
                .param("eventId", eventId)
                .update();
    }

    public long countUnpublished() {
        return jdbcClient.sql("SELECT count(*) FROM ingestion.events WHERE published_at IS NULL")
                .query(Long.class)
                .single();
    }
}
