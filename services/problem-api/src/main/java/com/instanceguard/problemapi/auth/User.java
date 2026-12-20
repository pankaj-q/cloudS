package com.instanceguard.problemapi.auth;

import com.instanceguard.contracts.security.UserRole;

import java.time.Instant;
import java.util.UUID;

/** Persisted account in {@code auth.users}. */
public record User(
        UUID id,
        String username,
        String passwordHash,
        UserRole role,
        boolean enabled,
        Instant createdAt,
        Instant lastLoginAt
) {
}
