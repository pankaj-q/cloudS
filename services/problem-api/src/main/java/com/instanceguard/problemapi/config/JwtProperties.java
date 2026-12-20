package com.instanceguard.problemapi.config;

import com.instanceguard.contracts.security.JwtContract;
import org.springframework.boot.context.properties.ConfigurationProperties;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * JWT issuing and verification settings. Tokens are HS256 with a shared secret of at least 32
 * bytes; the secret comes from {@code JWT_SECRET} and is never committed. The same settings
 * verify tokens on ingestion-service.
 *
 * @param secret HS256 key material (raw UTF-8 bytes), at least 32 bytes
 * @param issuer {@code iss} claim written and required (default {@code instanceguard})
 * @param ttl    access-token lifetime (default 1 hour)
 */
@ConfigurationProperties(prefix = "security.jwt")
public record JwtProperties(String secret, String issuer, Duration ttl) {

    private static final int MIN_SECRET_BYTES = 32;
    private static final Duration DEFAULT_TTL = Duration.ofHours(1);

    public JwtProperties {
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            throw new IllegalArgumentException(
                    "security.jwt.secret (JWT_SECRET) must be at least " + MIN_SECRET_BYTES + " bytes");
        }
        if (issuer == null || issuer.isBlank()) {
            issuer = JwtContract.ISSUER;
        }
        if (ttl == null) {
            ttl = DEFAULT_TTL;
        }
        if (ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("security.jwt.ttl (JWT_TTL) must be positive");
        }
    }

    /** HMAC-SHA256 key built from the raw UTF-8 bytes of {@link #secret}. */
    public SecretKey secretKey() {
        return new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }
}
