package com.instanceguard.detector.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;

/** Reads rule metadata/configuration from {@code detector.rules}. Rule logic itself is in code. */
@Repository
public class RuleRepository {

    private final JdbcClient jdbcClient;

    public RuleRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public List<RuleRow> findAll() {
        return jdbcClient.sql("""
                        SELECT code, title, description, remediation, default_severity, enabled
                        FROM detector.rules
                        ORDER BY code
                        """)
                .query((rs, rowNum) -> new RuleRow(
                        rs.getString("code"),
                        rs.getString("title"),
                        rs.getString("description"),
                        rs.getString("remediation"),
                        rs.getString("default_severity"),
                        rs.getBoolean("enabled")))
                .list();
    }

    /** Raw row; enums are parsed by the catalogue so one bad row cannot break the whole load. */
    public record RuleRow(
            String code,
            String title,
            String description,
            String remediation,
            String defaultSeverity,
            boolean enabled
    ) {
    }
}
