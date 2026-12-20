package com.instanceguard.detector.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.UUID;

/**
 * {@code detector.processed_events} is the idempotency ledger. The insert happens inside the same
 * transaction as the problem upserts: if processing fails and rolls back, the event is not marked
 * processed and a redelivery is evaluated again; if it commits, any redelivery sees the conflict
 * and is acknowledged without re-evaluating rules.
 */
@Repository
public class ProcessedEventRepository {

    private final JdbcClient jdbcClient;

    public ProcessedEventRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /** @return {@code true} if this delivery claimed the event, {@code false} if already processed */
    public boolean insertIfAbsent(UUID eventId, String eventType) {
        int rows = jdbcClient.sql("""
                        INSERT INTO detector.processed_events (event_id, event_type)
                        VALUES (:eventId, :eventType)
                        ON CONFLICT (event_id) DO NOTHING
                        """)
                .param("eventId", eventId)
                .param("eventType", eventType)
                .update();
        return rows == 1;
    }

    public int updateProblemsAffected(UUID eventId, int problemsAffected) {
        return jdbcClient.sql("""
                        UPDATE detector.processed_events
                        SET problems_affected = :problemsAffected
                        WHERE event_id = :eventId
                        """)
                .param("problemsAffected", problemsAffected)
                .param("eventId", eventId)
                .update();
    }
}
