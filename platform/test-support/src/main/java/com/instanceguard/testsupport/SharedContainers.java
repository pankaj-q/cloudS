package com.instanceguard.testsupport;

import org.flywaydb.core.Flyway;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Process-wide singleton Testcontainers shared by every integration test in a service module.
 * Starting PostgreSQL and RabbitMQ once per test JVM keeps the suite fast; tests isolate
 * themselves with unique identifiers and call {@link #truncateBusinessData()} where needed.
 *
 * <p>Containers are started lazily on first access and stopped by a JVM shutdown hook.
 */
public final class SharedContainers {

    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    private static final RabbitMQContainer RABBITMQ = new RabbitMQContainer("rabbitmq:4.4-alpine");
    private static final AtomicBoolean MIGRATED = new AtomicBoolean(false);

    static {
        POSTGRES.start();
        RABBITMQ.start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                RABBITMQ.stop();
            } catch (RuntimeException ignored) {
                // best effort on JVM shutdown
            }
            try {
                POSTGRES.stop();
            } catch (RuntimeException ignored) {
                // best effort on JVM shutdown
            }
        }));
    }

    private SharedContainers() {
    }

    public static PostgreSQLContainer postgres() {
        return POSTGRES;
    }

    public static RabbitMQContainer rabbitmq() {
        return RABBITMQ;
    }

    public static String jdbcUrl() {
        return POSTGRES.getJdbcUrl();
    }

    public static String postgresUsername() {
        return POSTGRES.getUsername();
    }

    public static String postgresPassword() {
        return POSTGRES.getPassword();
    }

    public static String rabbitHost() {
        return RABBITMQ.getHost();
    }

    public static int rabbitAmqpPort() {
        return RABBITMQ.getAmqpPort();
    }

    public static String rabbitUsername() {
        return RABBITMQ.getAdminUsername();
    }

    public static String rabbitPassword() {
        return RABBITMQ.getAdminPassword();
    }

    /**
     * Applies {@code classpath:db/migration} once per JVM. Safe to call from every
     * {@code @DynamicPropertySource} method.
     */
    public static void migratePostgres() {
        if (MIGRATED.compareAndSet(false, true)) {
            Flyway.configure()
                    .dataSource(jdbcUrl(), postgresUsername(), postgresPassword())
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();
        }
    }

    /**
     * Empties all business tables while keeping the schema and the seeded {@code detector.rules}.
     * Requires {@link #migratePostgres()} to have run.
     */
    public static void truncateBusinessData() {
        execute("""
                TRUNCATE TABLE detector.problem_transitions, detector.problems, detector.processed_events,
                               ingestion.events, ingestion.instances, auth.users
                RESTART IDENTITY CASCADE
                """);
    }

    public static void execute(String sql) {
        try (Connection connection = DriverManager.getConnection(jdbcUrl(), postgresUsername(), postgresPassword());
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to execute test SQL: " + sql, e);
        }
    }
}
