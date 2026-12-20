package com.instanceguard.problemapi.client;

import com.instanceguard.contracts.instance.InstanceView;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.retry.Retry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;

/**
 * Looks up instance metadata from ingestion-service's internal endpoint, relaying the caller's
 * Bearer token. Calls are wrapped programmatically in a Resilience4j retry and circuit breaker:
 *
 * <ul>
 *   <li>Retry: at most {@code retry-max-attempts} total attempts with exponential backoff and
 *       jitter; only I/O errors, timeouts, and 5xx responses are retried. 4xx responses are
 *       never retried.</li>
 *   <li>Circuit breaker: surrounds the retry as one logical lookup, so each lookup counts once
 *       toward the sliding window. 4xx responses do not trip the breaker.</li>
 *   <li>Timeouts come from the underlying {@code RestClient} request factory (connect + read).</li>
 * </ul>
 *
 * Failures never propagate to the HTTP layer: callers receive {@link InstanceLookup#fallback()}
 * and the problem detail response is served with the degradation flag set. The timer
 * {@code instanceguard.instance.lookup} is recorded with {@code outcome=success|fallback}.
 */
public class InstanceClient {

    public static final String METRIC_NAME = "instanceguard.instance.lookup";
    public static final String INSTANCE_NAME = "ingestion-instance-lookup";

    private static final Logger log = LoggerFactory.getLogger(InstanceClient.class);

    private final RestClient restClient;
    private final Retry retry;
    private final CircuitBreaker circuitBreaker;
    private final Clock clock;
    private final MeterRegistry meterRegistry;

    public InstanceClient(RestClient restClient,
                          Retry retry,
                          CircuitBreaker circuitBreaker,
                          Clock clock,
                          MeterRegistry meterRegistry) {
        this.restClient = restClient;
        this.retry = retry;
        this.circuitBreaker = circuitBreaker;
        this.clock = clock;
        this.meterRegistry = meterRegistry;
    }

    /** Whether a failed attempt is worth retrying: transport failures and 5xx only. */
    public static boolean isRetryable(Throwable throwable) {
        return throwable instanceof ResourceAccessException
                || throwable instanceof HttpServerErrorException;
    }

    /**
     * Fetches metadata for {@code instanceId}. Never throws for remote failures.
     *
     * @param instanceId          slug of the monitored instance
     * @param authorizationHeader the caller's {@code Authorization} header value, relayed verbatim
     */
    public InstanceLookup lookup(String instanceId, String authorizationHeader) {
        Instant startedAt = clock.instant();
        try {
            Supplier<InstanceView> remoteCall = () -> fetch(instanceId, authorizationHeader);
            Supplier<InstanceView> decorated = CircuitBreaker.decorateSupplier(
                    circuitBreaker, Retry.decorateSupplier(retry, remoteCall));
            InstanceView view = decorated.get();
            if (view == null) {
                return fallback(startedAt, instanceId, "empty response body");
            }
            record(startedAt, "success");
            return InstanceLookup.found(view);
        } catch (HttpClientErrorException.NotFound notFound) {
            // A 404 is a valid, successful answer: the instance is not registered.
            record(startedAt, "success");
            return InstanceLookup.notFound();
        } catch (RuntimeException ex) {
            return fallback(startedAt, instanceId, ex.getClass().getSimpleName());
        }
    }

    private InstanceView fetch(String instanceId, String authorizationHeader) {
        return restClient.get()
                .uri("/internal/v1/instances/{instanceId}", instanceId)
                .header(HttpHeaders.AUTHORIZATION, authorizationHeader)
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(InstanceView.class);
    }

    private InstanceLookup fallback(Instant startedAt, String instanceId, String reason) {
        log.warn("Instance lookup degraded for instance {}: {}", instanceId, reason);
        record(startedAt, "fallback");
        return InstanceLookup.fallback();
    }

    private void record(Instant startedAt, String outcome) {
        Duration duration = Duration.between(startedAt, clock.instant());
        if (duration.isNegative()) {
            duration = Duration.ZERO;
        }
        Timer.builder(METRIC_NAME)
                .description("Instance metadata lookups performed by problem-api")
                .tag("outcome", outcome)
                .register(meterRegistry)
                .record(duration);
    }
}
