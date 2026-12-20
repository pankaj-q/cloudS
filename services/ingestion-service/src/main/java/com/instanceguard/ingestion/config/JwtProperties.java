package com.instanceguard.ingestion.config;

import com.instanceguard.contracts.security.JwtContract;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.charset.StandardCharsets;

/**
 * JWT verification settings. HS256 with a shared secret of at least 32 bytes; the secret comes
 * from {@code JWT_SECRET} and is never committed. An empty or short secret fails startup loudly.
 */
@ConfigurationProperties(prefix = "security.jwt")
public record JwtProperties(String secret, String issuer) {

    private static final int MIN_SECRET_BYTES = 32;

    public JwtProperties {
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            throw new IllegalArgumentException(
                    "security.jwt.secret (JWT_SECRET) must be set to at least " + MIN_SECRET_BYTES + " bytes");
        }
        if (issuer == null || issuer.isBlank()) {
            issuer = JwtContract.ISSUER;
        }
    }
}
