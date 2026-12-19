package com.instanceguard.contracts.security;

/**
 * Shared JWT constants. problem-api is the only issuer; ingestion and problem-api verify tokens
 * with the same HS256 secret. The {@code sub} claim carries the username.
 */
public final class JwtContract {

    public static final String ISSUER = "instanceguard";
    public static final String CLAIM_ROLE = "role";
    public static final String CLAIM_USER_ID = "uid";

    private JwtContract() {
    }
}
