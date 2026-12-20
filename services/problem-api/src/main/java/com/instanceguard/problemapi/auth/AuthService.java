package com.instanceguard.problemapi.auth;

import com.instanceguard.contracts.security.JwtContract;
import com.instanceguard.contracts.security.UserRole;
import com.instanceguard.problemapi.web.dto.LoginRequest;
import com.instanceguard.problemapi.web.dto.LoginResponse;
import com.instanceguard.problemapi.web.dto.MeResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * Verifies credentials and issues access tokens. Unknown usernames, disabled accounts, and bad
 * passwords all produce the same generic failure; a BCrypt comparison is still performed for an
 * unknown username against a dummy hash so response timing does not reveal account existence.
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenService tokenService;
    private final Clock clock;
    private final String timingDummyHash;

    public AuthService(UserRepository userRepository,
                       PasswordEncoder passwordEncoder,
                       JwtTokenService tokenService,
                       Clock clock) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.tokenService = tokenService;
        this.clock = clock;
        this.timingDummyHash = passwordEncoder.encode("instanceguard-timing-equalizer");
    }

    @Transactional
    public LoginResponse login(LoginRequest request) {
        String username = request.username().trim();
        User user = userRepository.findByUsername(username).orElse(null);
        if (user == null) {
            passwordMatches(request.password(), timingDummyHash);
            log.debug("Login rejected: unknown username");
            throw new InvalidCredentialsException();
        }

        boolean matches = passwordMatches(request.password(), user.passwordHash());
        if (!matches || !user.enabled()) {
            log.debug("Login rejected for user id {}", user.id());
            throw new InvalidCredentialsException();
        }

        Instant now = clock.instant();
        userRepository.updateLastLogin(user.id(), now);
        JwtTokenService.IssuedToken issued = tokenService.issue(user);
        log.info("User {} ({}) logged in", user.username(), user.role());
        return new LoginResponse(issued.token(), "Bearer", issued.expiresAt(), user.username(), user.role());
    }

    public MeResponse me(Jwt jwt) {
        UUID id = UUID.fromString(jwt.getClaimAsString(JwtContract.CLAIM_USER_ID));
        UserRole role = UserRole.valueOf(jwt.getClaimAsString(JwtContract.CLAIM_ROLE));
        return new MeResponse(id, jwt.getSubject(), role);
    }

    private boolean passwordMatches(String rawPassword, String encodedPassword) {
        try {
            return passwordEncoder.matches(rawPassword, encodedPassword);
        } catch (IllegalArgumentException ex) {
            // BCrypt rejects passwords longer than its 72-byte input limit; treat as no match.
            return false;
        }
    }
}
