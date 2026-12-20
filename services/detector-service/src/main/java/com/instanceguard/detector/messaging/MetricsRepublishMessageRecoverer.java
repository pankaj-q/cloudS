package com.instanceguard.detector.messaging;

import com.instanceguard.contracts.messaging.EventMessaging;
import com.instanceguard.detector.metrics.DetectorMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.AmqpTemplate;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.retry.RepublishMessageRecoverer;
import org.springframework.core.retry.RetryPolicy;

/**
 * Republish recoverer that also records the DLQ metric. Used after transient processing failures
 * exhaust their retry attempts; the original message is republished to the dead-letter exchange
 * with the failure message, stack trace, and original exchange/routing key headers.
 *
 * <p>Spring Framework 7's {@code RetryTemplate} wraps every failure, including non-retryable
 * ones, and Spring AMQP forwards all of them to the recoverer. Failures the retry policy does not
 * consider retryable are therefore rejected here with {@link AmqpRejectAndDontRequeueException}
 * so RabbitMQ dead-letters them immediately instead of counting them as exhausted retries (and
 * without stamping retry headers onto them). Poison messages already counted their own DLQ
 * metric; they are rethrown unchanged so the broker's native dead-lettering (with {@code x-death})
 * applies.
 */
public class MetricsRepublishMessageRecoverer extends RepublishMessageRecoverer {

    public static final String DLQ_REASON_RETRIES_EXHAUSTED = "retries_exhausted";
    public static final String DLQ_REASON_NON_RETRYABLE = "non_retryable";

    private static final Logger log = LoggerFactory.getLogger(MetricsRepublishMessageRecoverer.class);

    private final DetectorMetrics metrics;
    private final RetryPolicy retryPolicy;

    public MetricsRepublishMessageRecoverer(
            AmqpTemplate errorTemplate,
            String errorExchange,
            String errorRoutingKey,
            DetectorMetrics metrics,
            RetryPolicy retryPolicy) {
        super(errorTemplate, errorExchange, errorRoutingKey);
        this.metrics = metrics;
        this.retryPolicy = retryPolicy;
        includeStackTrace(true);
    }

    @Override
    public void recover(Message message, Throwable cause) {
        if (cause == null || !retryPolicy.shouldRetry(cause)) {
            if (cause instanceof AmqpRejectAndDontRequeueException rejection) {
                throw rejection;
            }
            metrics.recordDlq(DLQ_REASON_NON_RETRYABLE);
            log.error("Non-retryable failure; rejecting message {} to DLQ: {}",
                    message.getMessageProperties().getMessageId(),
                    cause == null ? "unknown" : cause.getMessage());
            throw new AmqpRejectAndDontRequeueException("Non-retryable processing failure", cause);
        }

        metrics.recordDlq(DLQ_REASON_RETRIES_EXHAUSTED);
        message.getMessageProperties().setHeader(EventMessaging.FAILURE_HEADER, DLQ_REASON_RETRIES_EXHAUSTED);
        log.error("Retries exhausted; republishing message {} to DLQ: {}",
                message.getMessageProperties().getMessageId(), cause.getMessage());
        super.recover(message, cause);
    }
}
