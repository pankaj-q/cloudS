package com.instanceguard.migrations;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Applies the real migration files to an empty, throwaway PostgreSQL container and verifies the
 * schema contract the services depend on: versions, tables, seeded rules, and DB-level invariants.
 */
class MigrationTest {

    private static PostgreSQLContainer postgres;

    @BeforeAll
    static void startDatabaseAndMigrate() {
        postgres = new PostgreSQLContainer("postgres:17-alpine");
        postgres.start();

        Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration")
                .load()
                .migrate();
    }

    @AfterAll
    static void stopDatabase() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @Test
    void appliesBothMigrationsInOrderOnAnEmptyDatabase() throws SQLException {
        List<String> versions = new ArrayList<>();
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT version, success FROM flyway_schema_history ORDER BY installed_rank");
             ResultSet rs = statement.executeQuery()) {
            while (rs.next()) {
                assertThat(rs.getBoolean("success")).isTrue();
                versions.add(rs.getString("version"));
            }
        }
        assertThat(versions).containsExactly("1", "2");
    }

    @Test
    void createsExpectedSchemasAndTables() throws SQLException {
        try (Connection connection = connection()) {
            assertThat(queryStrings(connection,
                    "SELECT schema_name FROM information_schema.schemata WHERE schema_name IN ('ingestion','detector','auth')"))
                    .containsExactlyInAnyOrder("ingestion", "detector", "auth");

            assertThat(queryStrings(connection, """
                    SELECT table_schema || '.' || table_name
                    FROM information_schema.tables
                    WHERE table_schema IN ('ingestion','detector','auth')
                    """))
                    .containsExactlyInAnyOrder(
                            "ingestion.instances",
                            "ingestion.events",
                            "detector.rules",
                            "detector.problems",
                            "detector.problem_transitions",
                            "detector.processed_events",
                            "auth.users");

            assertThat(queryStrings(connection,
                    "SELECT indexname FROM pg_indexes WHERE schemaname = 'detector' AND indexname = 'ux_problems_open_dedupe'"))
                    .containsExactly("ux_problems_open_dedupe");
        }
    }

    @Test
    void seedsAllDetectorRules() throws SQLException {
        try (Connection connection = connection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT code, default_severity, enabled FROM detector.rules ORDER BY code")) {
            List<String> rules = new ArrayList<>();
            while (rs.next()) {
                assertThat(rs.getBoolean("enabled")).isTrue();
                rules.add(rs.getString("code") + "=" + rs.getString("default_severity"));
            }
            assertThat(rules).containsExactlyInAnyOrder(
                    "INSECURE_SSH_CONFIG=MEDIUM",
                    "SENSITIVE_PORT_EXPOSED=HIGH",
                    "SSH_BRUTE_FORCE=HIGH",
                    "SSH_OPEN_TO_WORLD=CRITICAL",
                    "VULNERABLE_PACKAGE=HIGH");
        }
    }

    @Test
    void partialUniqueIndexAllowsOnlyOneOpenProblemPerInstanceRuleAndDedupeKey() throws SQLException {
        String instanceId = "i-migration-test-1";
        insertInstance(instanceId);

        UUID firstOpen = UUID.randomUUID();
        insertProblem(firstOpen, instanceId, "SSH_BRUTE_FORCE", "sourceIp:203.0.113.7", "OPEN", null);

        UUID secondOpen = UUID.randomUUID();
        assertThatThrownBy(() -> insertProblem(
                secondOpen, instanceId, "SSH_BRUTE_FORCE", "sourceIp:203.0.113.7", "OPEN", null))
                .isInstanceOfSatisfying(SQLException.class, ex -> {
                    assertThat(ex.getSQLState()).isEqualTo("23505");
                    assertThat(ex.getMessage()).contains("ux_problems_open_dedupe");
                });

        // A different dedupe key is a different problem and must be allowed while OPEN.
        insertProblem(UUID.randomUUID(), instanceId, "SSH_BRUTE_FORCE", "sourceIp:198.51.100.9", "OPEN", null);

        // Closed problems are outside the partial index, so the same key can recur after closure.
        Instant closedAt = Instant.now();
        insertProblem(UUID.randomUUID(), instanceId, "SSH_BRUTE_FORCE", "sourceIp:203.0.113.7", "RESOLVED", closedAt);
        insertProblem(UUID.randomUUID(), instanceId, "SSH_BRUTE_FORCE", "sourceIp:203.0.113.7", "DISMISSED", closedAt);

        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT count(*) FROM detector.problems WHERE instance_id = ? AND dedupe_key = 'sourceIp:203.0.113.7'")) {
            statement.setString(1, instanceId);
            try (ResultSet rs = statement.executeQuery()) {
                rs.next();
                assertThat(rs.getInt(1)).isEqualTo(3);
            }
        }
    }

    @Test
    void closedProblemsMustRecordWhenTheyWereClosed() throws SQLException {
        String instanceId = "i-migration-test-2";
        insertInstance(instanceId);

        assertThatThrownBy(() -> insertProblem(
                UUID.randomUUID(), instanceId, "VULNERABLE_PACKAGE", "pkg:openssl", "RESOLVED", null))
                .isInstanceOfSatisfying(SQLException.class, ex ->
                        assertThat(ex.getSQLState()).isEqualTo("23514"));
    }

    @Test
    void eventsRequireARegisteredInstance() throws SQLException {
        UUID unknownInstanceEvent = UUID.randomUUID();
        assertThatThrownBy(() -> insertEvent(unknownInstanceEvent, "i-not-registered"))
                .isInstanceOfSatisfying(SQLException.class, ex ->
                        assertThat(ex.getSQLState()).isEqualTo("23503"));

        String instanceId = "i-migration-test-3";
        insertInstance(instanceId);
        insertEvent(unknownInstanceEvent, instanceId);

        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT count(*) FROM ingestion.events WHERE instance_id = ? AND published_at IS NULL")) {
            statement.setString(1, instanceId);
            try (ResultSet rs = statement.executeQuery()) {
                rs.next();
                assertThat(rs.getInt(1)).isEqualTo(1);
            }
        }
    }

    // ── helpers ────────────────────────────────────────────────────────────────

    private static Connection connection() throws SQLException {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    private static List<String> queryStrings(Connection connection, String sql) throws SQLException {
        List<String> values = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
            while (rs.next()) {
                values.add(rs.getString(1));
            }
        }
        return values;
    }

    private static void insertInstance(String instanceId) throws SQLException {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     INSERT INTO ingestion.instances (instance_id, hostname, region, os)
                     VALUES (?, ?, 'local', 'Ubuntu 24.04')
                     """)) {
            statement.setString(1, instanceId);
            statement.setString(2, instanceId + ".example.internal");
            statement.executeUpdate();
        }
    }

    private static void insertEvent(UUID eventId, String instanceId) throws SQLException {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     INSERT INTO ingestion.events (event_id, instance_id, event_type, schema_version, occurred_at, event)
                     VALUES (?, ?, 'PORT_SCAN', 1, now(), '{"type":"PORT_SCAN"}'::jsonb)
                     """)) {
            statement.setObject(1, eventId);
            statement.setString(2, instanceId);
            statement.executeUpdate();
        }
    }

    private static void insertProblem(
            UUID id, String instanceId, String ruleCode, String dedupeKey, String status, Instant closedAt)
            throws SQLException {
        Timestamp closedAtTimestamp = closedAt == null ? null : Timestamp.from(closedAt);
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     INSERT INTO detector.problems
                         (id, instance_id, rule_code, severity, status, dedupe_key, title, description,
                          remediation, first_seen_at, last_seen_at, closed_at)
                     VALUES (?, ?, ?, 'HIGH', ?, ?, 'title', 'description', 'remediation', now(), now(), ?)
                     """)) {
            statement.setObject(1, id);
            statement.setString(2, instanceId);
            statement.setString(3, ruleCode);
            statement.setString(4, status);
            statement.setString(5, dedupeKey);
            statement.setTimestamp(6, closedAtTimestamp);
            statement.executeUpdate();
        }
    }
}
