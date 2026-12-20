package com.instanceguard.testsupport;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

/**
 * Mint HS256 JWTs for integration tests without pulling in a JWT library. The token shape
 * mirrors what problem-api issues: {@code iss}, {@code sub}, {@code uid}, {@code role}, {@code iat},
 * {@code exp}.
 */
public final class TestJwt {

    private static final String ISSUER = "instanceguard";

    private TestJwt() {
    }

    public static String admin(String secret) {
        return token(secret, "test-admin", "ADMIN", Instant.now().plusSeconds(3600));
    }

    public static String viewer(String secret) {
        return token(secret, "test-viewer", "VIEWER", Instant.now().plusSeconds(3600));
    }

    public static String agent(String secret) {
        return token(secret, "test-agent", "AGENT", Instant.now().plusSeconds(3600));
    }

    public static String expired(String secret) {
        return token(secret, "test-viewer", "VIEWER", Instant.now().minusSeconds(60));
    }

    public static String token(String secret, String subject, String role, Instant expiresAt) {
        String header = "{\"alg\":\"HS256\",\"typ\":\"JWT\"}";
        long now = Instant.now().getEpochSecond();
        String claims = """
                {"iss":"%s","sub":"%s","uid":"%s","role":"%s","iat":%d,"exp":%d}"""
                .formatted(ISSUER, subject, UUID.randomUUID(), role, now, expiresAt.getEpochSecond());
        String signingInput = base64Url(header.getBytes(StandardCharsets.UTF_8))
                + "." + base64Url(claims.getBytes(StandardCharsets.UTF_8));
        return signingInput + "." + base64Url(hmacSha256(signingInput, secret));
    }

    private static byte[] hmacSha256(String input, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(input.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Unable to sign test JWT", e);
        }
    }

    private static String base64Url(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
