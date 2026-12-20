package com.instanceguard.problemapi.problem;

import com.instanceguard.contracts.problem.ProblemStatus;
import com.instanceguard.contracts.problem.RuleCode;
import com.instanceguard.contracts.problem.Severity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Read queries for the problem dashboard. The list query is built dynamically with only
 * allow-listed filter fragments and sort columns; every user value is a bound parameter.
 */
@Repository
public class ProblemQueryRepository {

    private final JdbcClient jdbcClient;

    public ProblemQueryRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public long count(ProblemListFilter filter) {
        Map<String, Object> params = new LinkedHashMap<>();
        String where = buildWhere(filter, params);
        String sql = """
                SELECT count(*)
                FROM detector.problems p
                JOIN detector.rules r ON r.code = p.rule_code
                """ + where;
        return jdbcClient.sql(sql).params(params).query(Long.class).single();
    }

    public List<ProblemListRow> findPage(ProblemListFilter filter) {
        Map<String, Object> params = new LinkedHashMap<>();
        String where = buildWhere(filter, params);
        String orderBy = orderBy(filter.sortField(), filter.ascending());
        params.put("limit", filter.size());
        params.put("offset", filter.offset());
        String sql = """
                SELECT p.id, p.instance_id, p.rule_code, r.title AS rule_title, p.severity, p.status,
                       p.title, p.occurrence_count, p.first_seen_at, p.last_seen_at, p.closed_at, p.version
                FROM detector.problems p
                JOIN detector.rules r ON r.code = p.rule_code
                """ + where + orderBy + " LIMIT :limit OFFSET :offset";
        return jdbcClient.sql(sql).params(params)
                .query((rs, rowNum) -> new ProblemListRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("instance_id"),
                        RuleCode.valueOf(rs.getString("rule_code")),
                        rs.getString("rule_title"),
                        Severity.valueOf(rs.getString("severity")),
                        ProblemStatus.valueOf(rs.getString("status")),
                        rs.getString("title"),
                        rs.getInt("occurrence_count"),
                        instant(rs, "first_seen_at"),
                        instant(rs, "last_seen_at"),
                        nullableInstant(rs, "closed_at"),
                        rs.getLong("version")))
                .list();
    }

    public Optional<ProblemDetailRow> findDetail(UUID id) {
        return jdbcClient.sql("""
                        SELECT p.id, p.instance_id, p.rule_code, r.title AS rule_title, p.severity, p.status,
                               p.dedupe_key, p.title, p.description, p.remediation, p.evidence::text AS evidence,
                               p.occurrence_count, p.first_seen_at, p.last_seen_at, p.closed_at,
                               p.closed_by, u.username AS closed_by_username, p.resolution_note,
                               p.version, p.created_at, p.updated_at
                        FROM detector.problems p
                        JOIN detector.rules r ON r.code = p.rule_code
                        LEFT JOIN auth.users u ON u.id = p.closed_by
                        WHERE p.id = :id
                        """)
                .param("id", id)
                .query((rs, rowNum) -> new ProblemDetailRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("instance_id"),
                        RuleCode.valueOf(rs.getString("rule_code")),
                        rs.getString("rule_title"),
                        Severity.valueOf(rs.getString("severity")),
                        ProblemStatus.valueOf(rs.getString("status")),
                        rs.getString("dedupe_key"),
                        rs.getString("title"),
                        rs.getString("description"),
                        rs.getString("remediation"),
                        rs.getString("evidence"),
                        rs.getInt("occurrence_count"),
                        instant(rs, "first_seen_at"),
                        instant(rs, "last_seen_at"),
                        nullableInstant(rs, "closed_at"),
                        rs.getObject("closed_by", UUID.class),
                        rs.getString("closed_by_username"),
                        rs.getString("resolution_note"),
                        rs.getLong("version"),
                        instant(rs, "created_at"),
                        instant(rs, "updated_at")))
                .optional();
    }

    public List<TransitionRow> findTransitions(UUID problemId) {
        return jdbcClient.sql("""
                        SELECT t.id, t.from_status, t.to_status, t.actor_user_id, u.username AS actor_username,
                               t.note, t.created_at
                        FROM detector.problem_transitions t
                        LEFT JOIN auth.users u ON u.id = t.actor_user_id
                        WHERE t.problem_id = :problemId
                        ORDER BY t.created_at ASC, t.id ASC
                        """)
                .param("problemId", problemId)
                .query((rs, rowNum) -> new TransitionRow(
                        rs.getLong("id"),
                        ProblemStatus.valueOf(rs.getString("from_status")),
                        ProblemStatus.valueOf(rs.getString("to_status")),
                        rs.getObject("actor_user_id", UUID.class),
                        rs.getString("actor_username"),
                        rs.getString("note"),
                        instant(rs, "created_at")))
                .list();
    }

    public List<SeverityCountRow> findSeverityCounts() {
        return jdbcClient.sql("""
                        SELECT severity,
                               count(*) FILTER (WHERE status = 'OPEN') AS open_count,
                               count(*) FILTER (WHERE status = 'RESOLVED') AS resolved_count,
                               count(*) FILTER (WHERE status = 'DISMISSED') AS dismissed_count
                        FROM detector.problems
                        GROUP BY severity
                        """)
                .query((rs, rowNum) -> new SeverityCountRow(
                        Severity.valueOf(rs.getString("severity")),
                        rs.getLong("open_count"),
                        rs.getLong("resolved_count"),
                        rs.getLong("dismissed_count")))
                .list();
    }

    public List<RuleRow> findRules() {
        return jdbcClient.sql("""
                        SELECT code, title, description, remediation, default_severity, enabled
                        FROM detector.rules
                        ORDER BY CASE default_severity
                                     WHEN 'CRITICAL' THEN 4
                                     WHEN 'HIGH' THEN 3
                                     WHEN 'MEDIUM' THEN 2
                                     ELSE 1
                                 END DESC,
                                 code ASC
                        """)
                .query((rs, rowNum) -> new RuleRow(
                        RuleCode.valueOf(rs.getString("code")),
                        rs.getString("title"),
                        rs.getString("description"),
                        rs.getString("remediation"),
                        Severity.valueOf(rs.getString("default_severity")),
                        rs.getBoolean("enabled")))
                .list();
    }

    private static String buildWhere(ProblemListFilter filter, Map<String, Object> params) {
        List<String> conditions = new ArrayList<>();
        if (filter.status() != null) {
            conditions.add("p.status = :status");
            params.put("status", filter.status().name());
        }
        if (filter.severity() != null) {
            conditions.add("p.severity = :severity");
            params.put("severity", filter.severity().name());
        }
        if (filter.ruleCode() != null) {
            conditions.add("p.rule_code = :ruleCode");
            params.put("ruleCode", filter.ruleCode().name());
        }
        if (filter.instanceId() != null) {
            conditions.add("p.instance_id = :instanceId");
            params.put("instanceId", filter.instanceId());
        }
        if (filter.q() != null) {
            conditions.add("(strpos(lower(p.title), lower(CAST(:q AS text))) > 0"
                    + " OR strpos(lower(p.description), lower(CAST(:q AS text))) > 0)");
            params.put("q", filter.q());
        }
        if (filter.from() != null) {
            conditions.add("p.last_seen_at >= :from");
            params.put("from", utc(filter.from()));
        }
        if (filter.to() != null) {
            conditions.add("p.last_seen_at <= :to");
            params.put("to", utc(filter.to()));
        }
        return conditions.isEmpty() ? "" : " WHERE " + String.join(" AND ", conditions);
    }

    private static String orderBy(SortField field, boolean ascending) {
        // Switch over the enum is the allow-list: no request text reaches the ORDER BY clause.
        String expression = switch (field) {
            case LAST_SEEN_AT -> "p.last_seen_at";
            case FIRST_SEEN_AT -> "p.first_seen_at";
            case SEVERITY -> "CASE p.severity WHEN 'CRITICAL' THEN 4 WHEN 'HIGH' THEN 3"
                    + " WHEN 'MEDIUM' THEN 2 ELSE 1 END";
            case CREATED_AT -> "p.created_at";
        };
        return " ORDER BY " + expression + (ascending ? " ASC" : " DESC") + ", p.id ASC";
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant();
    }

    private static Instant nullableInstant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
