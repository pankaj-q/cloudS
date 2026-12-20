package com.instanceguard.detector.persistence;

import com.instanceguard.detector.rules.DetectedProblem;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * Owns the detector's writes to {@code detector.problems}. A finding is inserted as OPEN or, if an
 * OPEN problem with the same {@code (instance_id, rule_code, dedupe_key)} already exists, refreshed
 * in place: severity/copy/evidence move to the latest observation, occurrence count increments,
 * {@code first_seen_at} keeps the earliest sighting, and {@code last_seen_at} keeps the latest.
 *
 * <p>The conflict target repeats the partial index predicate ({@code WHERE status = 'OPEN'}), so
 * closed problems are never touched and a recurrence after closure creates a fresh OPEN row.
 * Lifecycle columns ({@code status}, {@code closed_at}, {@code closed_by}, {@code resolution_note},
 * {@code version}) belong to problem-api and are not modified here.
 */
@Repository
public class ProblemRepository {

    private static final String UPSERT_SQL = """
            INSERT INTO detector.problems
                (id, instance_id, rule_code, severity, status, dedupe_key, title, description,
                 remediation, evidence, occurrence_count, first_seen_at, last_seen_at)
            VALUES (:id, :instanceId, :ruleCode, :severity, 'OPEN', :dedupeKey, :title, :description,
                    :remediation, CAST(:evidence AS jsonb), 1, :seenAt, :seenAt)
            ON CONFLICT (instance_id, rule_code, dedupe_key) WHERE status = 'OPEN'
            DO UPDATE SET
                severity         = EXCLUDED.severity,
                title            = EXCLUDED.title,
                description      = EXCLUDED.description,
                remediation      = EXCLUDED.remediation,
                evidence         = EXCLUDED.evidence,
                occurrence_count = detector.problems.occurrence_count + 1,
                first_seen_at    = LEAST(detector.problems.first_seen_at, EXCLUDED.first_seen_at),
                last_seen_at     = GREATEST(detector.problems.last_seen_at, EXCLUDED.last_seen_at),
                updated_at       = now()
            RETURNING id, (xmax = 0) AS inserted
            """;

    private final JdbcClient jdbcClient;
    private final JsonMapper jsonMapper;

    public ProblemRepository(JdbcClient jdbcClient, JsonMapper jsonMapper) {
        this.jdbcClient = jdbcClient;
        this.jsonMapper = jsonMapper;
    }

    public ProblemUpsertResult upsert(String instanceId, DetectedProblem finding) {
        UUID candidateId = UUID.randomUUID();
        String evidenceJson = jsonMapper.writeValueAsString(finding.evidence());
        OffsetDateTime seenAt = OffsetDateTime.ofInstant(finding.seenAt(), ZoneOffset.UTC);
        return jdbcClient.sql(UPSERT_SQL)
                .param("id", candidateId)
                .param("instanceId", instanceId)
                .param("ruleCode", finding.ruleCode().name())
                .param("severity", finding.severity().name())
                .param("dedupeKey", finding.dedupeKey())
                .param("title", finding.title())
                .param("description", finding.description())
                .param("remediation", finding.remediation())
                .param("evidence", evidenceJson)
                .param("seenAt", seenAt)
                .query((rs, rowNum) -> new ProblemUpsertResult(
                        rs.getObject("id", UUID.class),
                        rs.getBoolean("inserted")))
                .single();
    }
}
