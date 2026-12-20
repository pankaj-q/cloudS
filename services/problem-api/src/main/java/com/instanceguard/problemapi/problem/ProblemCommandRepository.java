package com.instanceguard.problemapi.problem;

import com.instanceguard.contracts.problem.ProblemStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/**
 * Writes owned by problem-api on {@code detector.problems} lifecycle columns and
 * {@code detector.problem_transitions}. Detection columns (severity, evidence, occurrence counts,
 * seen timestamps, …) are never touched here.
 */
@Repository
public class ProblemCommandRepository {

    private final JdbcClient jdbcClient;

    public ProblemCommandRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public Optional<ProblemLifecycleRow> findLifecycle(UUID id) {
        return jdbcClient.sql("SELECT id, status, version FROM detector.problems WHERE id = :id")
                .param("id", id)
                .query((rs, rowNum) -> new ProblemLifecycleRow(
                        rs.getObject("id", UUID.class),
                        ProblemStatus.valueOf(rs.getString("status")),
                        rs.getLong("version")))
                .optional();
    }

    /**
     * Applies a status change only when the row is still OPEN at the expected version.
     *
     * @return number of rows updated (0 when the optimistic lock or OPEN predicate failed)
     */
    public int updateStatus(UUID id,
                            long expectedVersion,
                            ProblemStatus target,
                            UUID actorId,
                            String note,
                            Instant now) {
        OffsetDateTime at = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        return jdbcClient.sql("""
                        UPDATE detector.problems
                        SET status = :status,
                            closed_at = :now,
                            closed_by = :actorId,
                            resolution_note = :note,
                            version = version + 1,
                            updated_at = :now
                        WHERE id = :id AND version = :expectedVersion AND status = 'OPEN'
                        """)
                .param("status", target.name())
                .param("now", at)
                .param("actorId", actorId)
                .param("note", note, Types.VARCHAR)
                .param("id", id)
                .param("expectedVersion", expectedVersion)
                .update();
    }

    public void insertTransition(UUID problemId,
                                 ProblemStatus fromStatus,
                                 ProblemStatus toStatus,
                                 UUID actorId,
                                 String note,
                                 Instant now) {
        jdbcClient.sql("""
                        INSERT INTO detector.problem_transitions
                            (problem_id, from_status, to_status, actor_user_id, note, created_at)
                        VALUES (:problemId, :fromStatus, :toStatus, :actorId, :note, :now)
                        """)
                .param("problemId", problemId)
                .param("fromStatus", fromStatus.name())
                .param("toStatus", toStatus.name())
                .param("actorId", actorId)
                .param("note", note, Types.VARCHAR)
                .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
                .update();
    }
}
