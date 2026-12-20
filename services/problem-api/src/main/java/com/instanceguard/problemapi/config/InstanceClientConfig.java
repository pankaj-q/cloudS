package com.instanceguard.problemapi.config;

import com.instanceguard.problemapi.client.InstanceClient;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedRetryMetrics;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

/**
 * Wires the ingestion lookup client: {@code RestClient} with explicit connect/read timeouts,
 * programmatic Resilience4j retry/circuit breaker instances, and Micrometer bindings for the
 * Resilience4j registries.
 */
@Configuration
public class InstanceClientConfig {

    @Bean
    public RestClient ingestionRestClient(IngestionClientProperties properties) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(properties.connectTimeout());
        requestFactory.setReadTimeout(properties.readTimeout());
        return RestClient.builder()
                .baseUrl(properties.baseUrl())
                .requestFactory(requestFactory)
                .build();
    }

    @Bean
    public RetryRegistry retryRegistry(IngestionClientProperties properties) {
        IntervalFunction backoff = IntervalFunction.ofExponentialRandomBackoff(
                properties.retryWaitDuration(),
                properties.retryMultiplier(),
                properties.retryJitterFactor());
        RetryConfig config = RetryConfig.custom()
                .maxAttempts(properties.retryMaxAttempts())
                .intervalFunction(backoff)
                .retryOnException(InstanceClient::isRetryable)
                .failAfterMaxAttempts(false)
                .build();
        return RetryRegistry.of(config);
    }

    @Bean
    public CircuitBreakerRegistry circuitBreakerRegistry(IngestionClientProperties properties) {
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(properties.circuitBreakerSlidingWindowSize())
                .minimumNumberOfCalls(properties.circuitBreakerMinimumCalls())
                .failureRateThreshold(properties.circuitBreakerFailureRateThreshold())
                .waitDurationInOpenState(properties.circuitBreakerOpenDuration())
                .permittedNumberOfCallsInHalfOpenState(properties.circuitBreakerHalfOpenCalls())
                // Client errors (4xx) mean ingestion answered correctly; they are not remote
                // outages and must not trip the breaker.
                .ignoreExceptions(HttpClientErrorException.class)
                .build();
        return CircuitBreakerRegistry.of(config);
    }

    @Bean
    public MeterBinder resilience4jMetrics(RetryRegistry retryRegistry,
                                           CircuitBreakerRegistry circuitBreakerRegistry) {
        return registry -> {
            TaggedRetryMetrics.ofRetryRegistry(retryRegistry).bindTo(registry);
            TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(circuitBreakerRegistry).bindTo(registry);
        };
    }

    @Bean
    public InstanceClient instanceClient(RestClient ingestionRestClient,
                                         RetryRegistry retryRegistry,
                                         CircuitBreakerRegistry circuitBreakerRegistry,
                                         MeterRegistry meterRegistry,
                                         java.time.Clock clock) {
        Retry retry = retryRegistry.retry(InstanceClient.INSTANCE_NAME);
        CircuitBreaker circuitBreaker = circuitBreakerRegistry.circuitBreaker(InstanceClient.INSTANCE_NAME);
        return new InstanceClient(ingestionRestClient, retry, circuitBreaker, clock, meterRegistry);
    }
}
