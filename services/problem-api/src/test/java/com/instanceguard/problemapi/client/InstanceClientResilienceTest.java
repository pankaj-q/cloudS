package com.instanceguard.problemapi.client;

import com.instanceguard.problemapi.support.StubIngestionServer;
import com.instanceguard.problemapi.support.StubIngestionServer.StubResponse;
import com.instanceguard.testsupport.SharedContainers;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Exercises the real {@link InstanceClient} (RestClient + Resilience4j decorators) against a
 * local stub HTTP server: retry classification, timeouts, circuit breaker opening, half-open
 * recovery, token relay, fallback degradation, and timer metrics.
 */
@SpringBootTest(properties = {
        "app.ingestion.retry-max-attempts=3",
        "app.ingestion.retry-wait-duration=10ms",
        "app.ingestion.retry-multiplier=2.0",
        "app.ingestion.retry-jitter-factor=0.0",
        "app.ingestion.connect-timeout=500ms",
        "app.ingestion.read-timeout=150ms",
        "app.ingestion.circuit-breaker-sliding-window-size=4",
        "app.ingestion.circuit-breaker-minimum-calls=4",
        "app.ingestion.circuit-breaker-failure-rate-threshold=50",
        "app.ingestion.circuit-breaker-open-duration=300ms",
        "app.ingestion.circuit-breaker-half-open-calls=2"
})
class InstanceClientResilienceTest {

    private static final String JWT_SECRET = "resilience-test-secret-at-least-32-bytes-long!!";
    private static final StubIngestionServer STUB = new StubIngestionServer();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        SharedContainers.migratePostgres();
        registry.add("spring.datasource.url", SharedContainers::jdbcUrl);
        registry.add("spring.datasource.username", SharedContainers::postgresUsername);
        registry.add("spring.datasource.password", SharedContainers::postgresPassword);
        registry.add("security.jwt.secret", () -> JWT_SECRET);
        registry.add("app.ingestion.base-url", STUB::baseUrl);
        // Seeder runs at startup if auth.users is empty.
        registry.add("app.seed.admin.username", () -> "admin");
        registry.add("app.seed.admin.password", () -> "admin-password-123");
        registry.add("app.seed.viewer.username", () -> "viewer");
        registry.add("app.seed.viewer.password", () -> "viewer-password-123");
        registry.add("app.seed.agent.username", () -> "agent");
        registry.add("app.seed.agent.password", () -> "agent-password-123");
    }

    @AfterAll
    static void stopStub() {
        STUB.close();
    }

    @Autowired
    private InstanceClient instanceClient;
    @Autowired
    private MeterRegistry meterRegistry;
    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @BeforeEach
    void resetState() {
        STUB.reset();
        breaker().reset();
    }

    @Test
    void retriesServerErrorsAndRelaysAuthorization() {
        long successBefore = timerCount("success");
        STUB.setHandler((id, auth) -> STUB.requestCount() <= 2
                ? StubResponse.status(503)
                : StubResponse.ok(StubIngestionServer.instanceJson(id, "web-01")));

        InstanceLookup result = instanceClient.lookup("i-retry", "Bearer admin-token");

        assertThat(result.degraded()).isFalse();
        assertThat(result.instance()).isNotNull();
        assertThat(result.instance().hostname()).isEqualTo("web-01");
        assertThat(result.instance().instanceId()).isEqualTo("i-retry");
        assertThat(STUB.requestCount()).isEqualTo(3);
        assertThat(STUB.lastAuthorization()).isEqualTo("Bearer admin-token");
        assertThat(timerCount("success")).isEqualTo(successBefore + 1);
        assertThat(breaker().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void doesNotRetryClientErrors() {
        long successBefore = timerCount("success");
        STUB.setHandler((id, auth) -> StubResponse.status(404));

        InstanceLookup notFound = instanceClient.lookup("i-missing", "Bearer viewer-token");

        assertThat(notFound.instance()).isNull();
        assertThat(notFound.degraded()).isFalse();
        assertThat(STUB.requestCount()).isEqualTo(1);
        assertThat(timerCount("success")).isEqualTo(successBefore + 1);

        STUB.reset();
        STUB.setHandler((id, auth) -> StubResponse.status(403));
        long fallbackBefore = timerCount("fallback");

        InstanceLookup forbidden = instanceClient.lookup("i-forbidden", "Bearer wrong-role-token");

        assertThat(forbidden.instance()).isNull();
        assertThat(forbidden.degraded()).isTrue();
        assertThat(STUB.requestCount()).isEqualTo(1);
        assertThat(timerCount("fallback")).isEqualTo(fallbackBefore + 1);
        assertThat(breaker().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void retriesTimeoutsThenFallsBack() {
        long fallbackBefore = timerCount("fallback");
        STUB.setHandler((id, auth) -> StubResponse.delayed(
                200, StubIngestionServer.instanceJson(id, "slow"), Duration.ofMillis(800)));

        InstanceLookup result = instanceClient.lookup("i-slow", "Bearer admin-token");

        assertThat(result.instance()).isNull();
        assertThat(result.degraded()).isTrue();
        assertThat(STUB.requestCount()).isEqualTo(3);
        assertThat(timerCount("fallback")).isEqualTo(fallbackBefore + 1);
    }

    @Test
    void opensCircuitBreakerSkipsRemoteCallsAndRecoversInHalfOpen() throws Exception {
        STUB.setHandler((id, auth) -> StubResponse.status(503));

        for (int i = 0; i < 4; i++) {
            InstanceLookup result = instanceClient.lookup("i-down", "Bearer admin-token");
            assertThat(result.degraded()).isTrue();
        }
        assertThat(STUB.requestCount()).isEqualTo(12); // 4 logical lookups × 3 attempts
        assertThat(breaker().getState()).isEqualTo(CircuitBreaker.State.OPEN);

        // While OPEN the breaker short-circuits before any retry or HTTP call happens.
        InstanceLookup shortCircuited = instanceClient.lookup("i-down", "Bearer admin-token");
        assertThat(shortCircuited.instance()).isNull();
        assertThat(shortCircuited.degraded()).isTrue();
        assertThat(STUB.requestCount()).isEqualTo(12);

        // After wait-duration-in-open-state the next calls are HALF_OPEN probes; both must
        // succeed (permitted-number-of-calls-in-half-open-state=2) before the breaker closes.
        Thread.sleep(400);
        STUB.reset();
        STUB.setHandler((id, auth) -> StubResponse.ok(StubIngestionServer.instanceJson(id, "recovered")));

        InstanceLookup firstProbe = instanceClient.lookup("i-down", "Bearer admin-token");

        assertThat(firstProbe.degraded()).isFalse();
        assertThat(firstProbe.instance()).isNotNull();
        assertThat(firstProbe.instance().hostname()).isEqualTo("recovered");
        assertThat(STUB.requestCount()).isEqualTo(1);
        assertThat(breaker().getState()).isEqualTo(CircuitBreaker.State.HALF_OPEN);

        InstanceLookup secondProbe = instanceClient.lookup("i-down", "Bearer admin-token");

        assertThat(secondProbe.degraded()).isFalse();
        assertThat(STUB.requestCount()).isEqualTo(2);
        assertThat(breaker().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void resilience4jMetricsAreBoundToMicrometer() {
        STUB.setHandler((id, auth) -> StubResponse.status(503));
        instanceClient.lookup("i-metrics", "Bearer admin-token");

        boolean hasCircuitBreakerMetrics = meterRegistry.getMeters().stream()
                .map(Meter::getId)
                .map(Meter.Id::getName)
                .anyMatch(name -> name.startsWith("resilience4j.circuitbreaker"));
        boolean hasRetryMetrics = meterRegistry.getMeters().stream()
                .map(Meter::getId)
                .map(Meter.Id::getName)
                .anyMatch(name -> name.startsWith("resilience4j.retry"));
        assertThat(hasCircuitBreakerMetrics).isTrue();
        assertThat(hasRetryMetrics).isTrue();
    }

    private CircuitBreaker breaker() {
        return circuitBreakerRegistry.circuitBreaker(InstanceClient.INSTANCE_NAME);
    }

    private long timerCount(String outcome) {
        Timer timer = meterRegistry.find(InstanceClient.METRIC_NAME).tag("outcome", outcome).timer();
        return timer == null ? 0 : timer.count();
    }
}
