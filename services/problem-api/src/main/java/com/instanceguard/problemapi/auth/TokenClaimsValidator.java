package com.instanceguard.problemapi.auth;

import com.instanceguard.contracts.security.JwtContract;
import com.instanceguard.contracts.security.UserRole;
import com.instanceguard.problemapi.config.JwtProperties;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.UUID;

/**
 * Verifies the custom claims problem-api depends on: a UUID {@code uid} for actor attribution
 * and a recognised {@code role}. Missing or malformed claims make the token invalid (401) rather
 * than surfacing later as a 403/500.
 */
public class TokenClaimsValidator implements OAuth2TokenValidator<Jwt> {

    private static final OAuth2Error INVALID_CLAIMS =
            new OAuth2Error("invalid_token", "The token is missing required claims or carries invalid values", null);

    private final String expectedIssuer;

    public TokenClaimsValidator(String expectedIssuer) {
        this.expectedIssuer = expectedIssuer;
    }

    @Override
    public OAuth2TokenValidatorResult validate(Jwt token) {
        if (token == null) {
            return OAuth2TokenValidatorResult.failure(INVALID_CLAIMS);
        }
        if (!expectedIssuer.equals(token.getClaimAsString("iss"))) {
            return OAuth2TokenValidatorResult.failure(INVALID_CLAIMS);
        }
        String subject = token.getSubject();
        if (subject == null || subject.isBlank()) {
            return OAuth2TokenValidatorResult.failure(INVALID_CLAIMS);
        }
        String role = token.getClaimAsString(JwtContract.CLAIM_ROLE);
        if (role == null || !isKnownRole(role)) {
            return OAuth2TokenValidatorResult.failure(INVALID_CLAIMS);
        }
        String userId = token.getClaimAsString(JwtContract.CLAIM_USER_ID);
        if (userId == null || !isUuid(userId)) {
            return OAuth2TokenValidatorResult.failure(INVALID_CLAIMS);
        }
        return OAuth2TokenValidatorResult.success();
    }

    private static boolean isKnownRole(String role) {
        for (UserRole candidate : UserRole.values()) {
            if (candidate.name().equals(role)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isUuid(String value) {
        try {
            UUID.fromString(value);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
