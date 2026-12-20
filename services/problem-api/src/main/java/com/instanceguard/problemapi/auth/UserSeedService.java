package com.instanceguard.problemapi.auth;

import com.instanceguard.contracts.security.UserRole;
import com.instanceguard.problemapi.config.SeedProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Creates the bootstrap ADMIN, VIEWER, and AGENT accounts on first start when {@code auth.users}
 * is empty. A transaction-scoped advisory lock serializes concurrent replicas so the table is
 * seeded exactly once even when several instances start together. Passwords are BCrypt-hashed;
 * plaintext seed values are never logged.
 */
@Service
public class UserSeedService {

    private static final Logger log = LoggerFactory.getLogger(UserSeedService.class);
    private static final String SEED_LOCK_SQL =
            "SELECT pg_advisory_xact_lock(hashtext('instanceguard.auth.seed'))";
    private static final int MIN_PASSWORD_LENGTH = 8;

    private final JdbcClient jdbcClient;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    public UserSeedService(JdbcClient jdbcClient, UserRepository userRepository, PasswordEncoder passwordEncoder) {
        this.jdbcClient = jdbcClient;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
    }

    /**
     * Seeds the configured users if the table is empty.
     *
     * @return number of users inserted (0 when already seeded)
     */
    @Transactional
    public int seedIfEmpty(SeedProperties properties) {
        // Serializes concurrent replicas on the same database; released at transaction end.
        jdbcClient.sql(SEED_LOCK_SQL).query().singleRow();
        if (userRepository.count() > 0) {
            return 0;
        }
        validate(properties);
        insert(properties.admin(), UserRole.ADMIN);
        insert(properties.viewer(), UserRole.VIEWER);
        insert(properties.agent(), UserRole.AGENT);
        log.info("Seeded bootstrap users into auth.users: ADMIN, VIEWER, AGENT");
        return 3;
    }

    private void insert(SeedProperties.SeedUser user, UserRole role) {
        userRepository.insert(UUID.randomUUID(), user.username().trim(),
                passwordEncoder.encode(user.password()), role);
    }

    private static void validate(SeedProperties properties) {
        require(properties != null ? properties.admin() : null, "ADMIN");
        require(properties.viewer(), "VIEWER");
        require(properties.agent(), "AGENT");
        if (properties.admin().username().trim().equals(properties.viewer().username().trim())
                || properties.admin().username().trim().equals(properties.agent().username().trim())
                || properties.viewer().username().trim().equals(properties.agent().username().trim())) {
            throw new IllegalStateException("SEED_*_USERNAME values must be distinct");
        }
    }

    private static void require(SeedProperties.SeedUser user, String role) {
        if (user == null || user.username() == null || user.username().isBlank()) {
            throw new IllegalStateException(
                    "auth.users is empty and SEED_" + role + "_USERNAME is not set; cannot seed " + role + " user");
        }
        if (user.username().trim().length() > 64) {
            throw new IllegalStateException("SEED_" + role + "_USERNAME must be at most 64 characters");
        }
        if (user.password() == null || user.password().length() < MIN_PASSWORD_LENGTH) {
            throw new IllegalStateException(
                    "auth.users is empty and SEED_" + role + "_PASSWORD must be at least "
                            + MIN_PASSWORD_LENGTH + " characters");
        }
    }
}
