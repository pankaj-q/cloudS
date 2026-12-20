package com.instanceguard.detector.config;

import com.instanceguard.contracts.messaging.EventMessaging;
import com.instanceguard.detector.messaging.MetricsRepublishMessageRecoverer;
import com.instanceguard.detector.metrics.DetectorMetrics;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.config.RetryInterceptorBuilder;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.retry.MessageRecoverer;
import org.springframework.boot.amqp.autoconfigure.SimpleRabbitListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.core.retry.RetryPolicy;

/**
 * Declares the shared topology (idempotent with ingestion) and builds the consumer container
 * factory.
 *
 * <p>Retry policy: only transient database failures are retried ({@code max-attempts} total
 * attempts, exponential backoff starting at 500 ms ×2, capped at 2 s). Exhausted messages are
 * republished to the DLQ and acknowledged. Non-retryable failures (including poison messages)
 * bypass retry and are rejected without requeue so RabbitMQ dead-letters them immediately.
 * The default {@code AUTO} acknowledge mode acknowledges only after the listener (and recoverer)
 * returns normally.
 */
@Configuration
public class RabbitConfig {

    @Bean
    public Declarables eventTopology() {
        TopicExchange eventsExchange = new TopicExchange(EventMessaging.EVENTS_EXCHANGE, true, false);
        DirectExchange deadLetterExchange = new DirectExchange(EventMessaging.DEAD_LETTER_EXCHANGE, true, false);

        Queue eventsQueue = QueueBuilder.durable(EventMessaging.EVENTS_QUEUE)
                .deadLetterExchange(EventMessaging.DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(EventMessaging.DEAD_LETTER_ROUTING_KEY)
                .build();
        Queue deadLetterQueue = QueueBuilder.durable(EventMessaging.DEAD_LETTER_QUEUE).build();

        return new Declarables(
                eventsExchange,
                deadLetterExchange,
                eventsQueue,
                deadLetterQueue,
                BindingBuilder.bind(eventsQueue).to(eventsExchange).with(EventMessaging.EVENTS_ROUTING_KEY_PATTERN),
                BindingBuilder.bind(deadLetterQueue).to(deadLetterExchange).with(EventMessaging.DEAD_LETTER_ROUTING_KEY));
    }

    @Bean
    public SimpleRabbitListenerContainerFactory rabbitListenerContainerFactory(
            SimpleRabbitListenerContainerFactoryConfigurer configurer,
            ConnectionFactory connectionFactory,
            RabbitTemplate rabbitTemplate,
            DetectorProperties properties,
            DetectorMetrics metrics) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        configurer.configure(factory, connectionFactory);
        factory.setAdviceChain(retryInterceptor(rabbitTemplate, properties, metrics));
        // Unrecoverable failures (bugs, poison) go to the DLQ instead of being requeued forever.
        factory.setDefaultRequeueRejected(false);
        return factory;
    }

    private MethodInterceptor retryInterceptor(
            RabbitTemplate rabbitTemplate, DetectorProperties properties, DetectorMetrics metrics) {
        long retries = Math.max(0, properties.retryMaxAttempts() - 1L);
        RetryPolicy retryPolicy = RetryPolicy.builder()
                .includes(TransientDataAccessException.class,
                        RecoverableDataAccessException.class,
                        DataAccessResourceFailureException.class)
                .maxRetries(retries)
                .delay(properties.retryInitialInterval())
                .multiplier(properties.retryMultiplier())
                .maxDelay(properties.retryMaxDelay())
                .build();
        MessageRecoverer recoverer = new MetricsRepublishMessageRecoverer(
                rabbitTemplate,
                EventMessaging.DEAD_LETTER_EXCHANGE,
                EventMessaging.DEAD_LETTER_ROUTING_KEY,
                metrics,
                retryPolicy);

        return RetryInterceptorBuilder.stateless()
                .retryPolicy(retryPolicy)
                .recoverer(recoverer)
                .build();
    }
}
