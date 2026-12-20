package com.instanceguard.problemapi.config;

import com.instanceguard.contracts.security.JwtContract;
import com.instanceguard.problemapi.auth.TokenClaimsValidator;
import com.instanceguard.problemapi.web.ProblemFactory;
import com.instanceguard.problemapi.web.SecurityProblemWriter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Stateless JWT resource server and the public surface's authorization rules.
 *
 * <ul>
 *   <li>{@code POST /api/v1/auth/login}: public (issues tokens)</li>
 *   <li>{@code GET /api/v1/auth/me}: any authenticated identity</li>
 *   <li>{@code GET /api/v1/problems/**}, {@code GET /api/v1/rules}: ADMIN or VIEWER</li>
 *   <li>{@code PATCH /api/v1/problems/* /status}: ADMIN only</li>
 *   <li>health/info/prometheus: open (Prometheus scrapes on the internal network)</li>
 *   <li>everything else: authenticated, then MVC answers 404/405; method security repeats the
 *       role checks on service methods as defence in depth</li>
 * </ul>
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    private static final String ROLE_ADMIN = "ADMIN";
    private static final String ROLE_VIEWER = "VIEWER";

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http, JwtAuthenticationConverter jwtAuthenticationConverter, SecurityProblemWriter problemWriter)
            throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info", "/actuator/prometheus")
                        .permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/login").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/auth/me").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/problems", "/api/v1/problems/**", "/api/v1/rules")
                        .hasAnyRole(ROLE_ADMIN, ROLE_VIEWER)
                        .requestMatchers(HttpMethod.PATCH, "/api/v1/problems/*/status").hasRole(ROLE_ADMIN)
                        // Default deny anonymous access; MVC then answers 404/405 for authenticated
                        // callers hitting unknown paths or unsupported methods.
                        .anyRequest().authenticated())
                .oauth2ResourceServer(resourceServer -> resourceServer
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter))
                        .authenticationEntryPoint((request, response, authException) -> problemWriter.write(
                                request, response, 401, ProblemFactory.CODE_UNAUTHORIZED, "Unauthorized",
                                "A valid Bearer token is required"))
                        .accessDeniedHandler((request, response, accessDeniedException) -> problemWriter.write(
                                request, response, 403, ProblemFactory.CODE_FORBIDDEN, "Forbidden",
                                "The authenticated identity is not allowed to perform this action")))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, authException) -> problemWriter.write(
                                request, response, 401, ProblemFactory.CODE_UNAUTHORIZED, "Unauthorized",
                                "A valid Bearer token is required"))
                        .accessDeniedHandler((request, response, accessDeniedException) -> problemWriter.write(
                                request, response, 403, ProblemFactory.CODE_FORBIDDEN, "Forbidden",
                                "The authenticated identity is not allowed to perform this action")));
        return http.build();
    }

    @Bean
    public JwtDecoder jwtDecoder(JwtProperties properties) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(properties.secretKey())
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(properties.issuer()),
                new TokenClaimsValidator(properties.issuer())));
        return decoder;
    }

    @Bean
    public JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authoritiesConverter = new JwtGrantedAuthoritiesConverter();
        authoritiesConverter.setAuthoritiesClaimName(JwtContract.CLAIM_ROLE);
        authoritiesConverter.setAuthorityPrefix("ROLE_");

        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authoritiesConverter);
        converter.setPrincipalClaimName("sub");
        return converter;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
