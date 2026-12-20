package com.instanceguard.ingestion.config;

import com.instanceguard.contracts.security.JwtContract;
import com.instanceguard.ingestion.web.SecurityProblemWriter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;

/**
 * Stateless JWT resource server. Tokens are issued by problem-api (HS256, shared secret) with a
 * single {@code role} claim mapped to {@code ROLE_<role>}.
 *
 * <ul>
 *   <li>{@code /api/v1/instances/**} and {@code /api/v1/events}: AGENT or ADMIN</li>
 *   <li>{@code /internal/v1/instances/**}: ADMIN or VIEWER (called by problem-api; reachable only
 *       on the internal network, never through the gateway)</li>
 *   <li>health/info/prometheus: open (metrics are scraped by Prometheus on the internal network)</li>
 * </ul>
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    private static final String ROLE_AGENT = "AGENT";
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
                        .requestMatchers(HttpMethod.PUT, "/api/v1/instances/*").hasAnyRole(ROLE_AGENT, ROLE_ADMIN)
                        .requestMatchers(HttpMethod.POST, "/api/v1/events").hasAnyRole(ROLE_AGENT, ROLE_ADMIN)
                        .requestMatchers(HttpMethod.GET, "/internal/v1/instances/*").hasAnyRole(ROLE_ADMIN, ROLE_VIEWER)
                        // Everything not explicitly permitted above requires a valid token; no
                        // anonymous access exists. MVC then answers 404/405 for unknown paths
                        // and methods, while method security guards the service layer as well.
                        .anyRequest().authenticated())
                .oauth2ResourceServer(resourceServer -> resourceServer
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter))
                        .authenticationEntryPoint((request, response, authException) -> problemWriter.write(
                                request, response, 401, "UNAUTHORIZED", "Unauthorized",
                                "A valid Bearer token is required"))
                        .accessDeniedHandler((request, response, accessDeniedException) -> problemWriter.write(
                                request, response, 403, "FORBIDDEN", "Forbidden",
                                "The authenticated identity is not allowed to perform this action")))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, authException) -> problemWriter.write(
                                request, response, 401, "UNAUTHORIZED", "Unauthorized",
                                "A valid Bearer token is required"))
                        .accessDeniedHandler((request, response, accessDeniedException) -> problemWriter.write(
                                request, response, 403, "FORBIDDEN", "Forbidden",
                                "The authenticated identity is not allowed to perform this action")));
        return http.build();
    }

    @Bean
    public JwtDecoder jwtDecoder(JwtProperties properties) {
        SecretKey key = new SecretKeySpec(properties.secret().getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(key)
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(properties.issuer()));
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
}
