package com.instanceguard.problemapi.auth;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Unit tests for the custom claim validator run by the JWT decoder. */
class TokenClaimsValidatorTest {

    private static final String ISSUER = "instanceguard";
    private final TokenClaimsValidator validator = new TokenClaimsValidator(ISSUER);

    @Test
    void acceptsCompleteToken() {
        Jwt jwt = jwt("alice", UUID.randomUUID().toString(), "ADMIN", ISSUER, 3600);
        assertThat(validator.validate(jwt).hasErrors()).isFalse();
    }

    @Test
    void acceptsEveryKnownRole() {
        for (String role : new String[]{"ADMIN", "VIEWER", "AGENT"}) {
            Jwt jwt = jwt("alice", UUID.randomUUID().toString(), role, ISSUER, 3600);
            assertThat(validator.validate(jwt).hasErrors()).as(role).isFalse();
        }
    }

    @Test
    void rejectsWrongIssuer() {
        Jwt jwt = jwt("alice", UUID.randomUUID().toString(), "ADMIN", "someone-else", 3600);
        assertThat(validator.validate(jwt).hasErrors()).isTrue();
    }

    @Test
    void rejectsMissingSubject() {
        Jwt jwt = jwt(null, UUID.randomUUID().toString(), "ADMIN", ISSUER, 3600);
        assertThat(validator.validate(jwt).hasErrors()).isTrue();
    }

    @Test
    void rejectsMissingOrMalformedUserId() {
        assertThat(validator.validate(jwt("alice", null, "ADMIN", ISSUER, 3600)).hasErrors()).isTrue();
        assertThat(validator.validate(jwt("alice", "not-a-uuid", "ADMIN", ISSUER, 3600)).hasErrors()).isTrue();
    }

    @Test
    void rejectsUnknownOrMissingRole() {
        assertThat(validator.validate(jwt("alice", UUID.randomUUID().toString(), "SUPERUSER", ISSUER, 3600))
                .hasErrors()).isTrue();
        assertThat(validator.validate(jwt("alice", UUID.randomUUID().toString(), null, ISSUER, 3600))
                .hasErrors()).isTrue();
    }

    @Test
    void rejectsNullToken() {
        assertThat(validator.validate(null).hasErrors()).isTrue();
    }

    private static Jwt jwt(String subject, String uid, String role, String issuer, long expiresInSeconds) {
        Jwt.Builder builder = Jwt.withTokenValue("token")
                .header("alg", "HS256")
                .claim("iss", issuer)
                .issuedAt(java.time.Instant.now())
                .expiresAt(java.time.Instant.now().plusSeconds(expiresInSeconds));
        if (subject != null) {
            builder.subject(subject);
        }
        if (uid != null) {
            builder.claim("uid", uid);
        }
        if (role != null) {
            builder.claim("role", role);
        }
        return builder.build();
    }
}
