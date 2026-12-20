package com.instanceguard.problemapi.auth;

import com.instanceguard.contracts.security.UserRole;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/** Explicit SQL access to {@code auth.users}. */
@Repository
public class UserRepository {

    private final JdbcClient jdbcClient;

    public UserRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public Optional<User> findByUsername(String username) {
        return jdbcClient.sql("""
                        SELECT id, username, password_hash, role, enabled, created_at, last_login_at
                        FROM auth.users
                        WHERE username = :username
                        """)
                .param("username", username)
                .query((rs, rowNum) -> map(rs))
                .optional();
    }

    public Optional<User> findById(UUID id) {
        return jdbcClient.sql("""
                        SELECT id, username, password_hash, role, enabled, created_at, last_login_at
                        FROM auth.users
                        WHERE id = :id
                        """)
                .param("id", id)
                .query((rs, rowNum) -> map(rs))
                .optional();
    }

    public long count() {
        return jdbcClient.sql("SELECT count(*) FROM auth.users").query(Long.class).single();
    }

    public void insert(UUID id, String username, String passwordHash, UserRole role) {
        jdbcClient.sql("""
                        INSERT INTO auth.users (id, username, password_hash, role, enabled)
                        VALUES (:id, :username, :passwordHash, :role, TRUE)
                        """)
                .param("id", id)
                .param("username", username)
                .param("passwordHash", passwordHash)
                .param("role", role.name())
                .update();
    }

    public void updateLastLogin(UUID id, Instant at) {
        jdbcClient.sql("""
                        UPDATE auth.users
                        SET last_login_at = :at
                        WHERE id = :id
                        """)
                .param("at", OffsetDateTime.ofInstant(at, ZoneOffset.UTC))
                .param("id", id)
                .update();
    }

    private static User map(java.sql.ResultSet rs) throws java.sql.SQLException {
        OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
        OffsetDateTime lastLoginAt = rs.getObject("last_login_at", OffsetDateTime.class);
        return new User(
                rs.getObject("id", UUID.class),
                rs.getString("username"),
                rs.getString("password_hash"),
                UserRole.valueOf(rs.getString("role")),
                rs.getBoolean("enabled"),
                createdAt.toInstant(),
                lastLoginAt == null ? null : lastLoginAt.toInstant());
    }
}
