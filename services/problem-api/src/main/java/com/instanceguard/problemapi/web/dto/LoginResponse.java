package com.instanceguard.problemapi.web.dto;

import com.instanceguard.contracts.security.UserRole;

import java.time.Instant;

/** Successful login payload; {@code expiresAt} equals the token's {@code exp} claim. */
public record LoginResponse(
        String token,
        String tokenType,
        Instant expiresAt,
        String username,
        UserRole role
) {
}
