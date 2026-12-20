package com.instanceguard.ingestion.messaging;

import com.instanceguard.ingestion.config.OutboxProperties;
import com.instanceguard.ingestion.domain.OutboxEvent;
import com.instanceguard.ingestion.metrics.EventMetrics;
import com.instanceguard.ingestion.persistence.EventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;

/**
 * The single publish path for ingestion. Each tick claims a batch of unpublished events
 * ({@code FOR UPDATE SKIP LOCKED}), publishes them with confirms, and marks each one published
 * only after the broker acknowledged it. A failed publish leaves the row pending for the next
 * tick and stops the batch early (the broker is likely unhealthy).
 */
@Component
@ConditionalOnProperty(name = "app.outbox.relay-enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final EventRepository eventRepository;
    private final OutboxPublisher outboxPublisher;
    private final OutboxProperties properties;
    private final EventMetrics metrics;
    private final Clock clock;

    public OutboxRelay(EventRepository eventRepository,
                       OutboxPublisher outboxPublisher,
                       OutboxProperties properties,
                       EventMetrics metrics,
                       Clock clock) {
        this.eventRepository = eventRepository;
        this.outboxPublisher = outboxPublisher;
        this.properties = properties;
        this.metrics = metrics;
        this.clock = clock;
    }

    @Scheduled(
            fixedDelayString = "${app.outbox.relay-interval:1s}",
            initialDelayString = "${app.outbox.relay-initial-delay:1s}")
    @Transactional
    public void relayPending() {
        List<OutboxEvent> batch = eventRepository.claimUnpublished(properties.batchSize());
        if (batch.isEmpty()) {
            return;
        }

        int published = 0;
        for (OutboxEvent event : batch) {
            try {
                outboxPublisher.publish(event);
                eventRepository.markPublished(event.eventId(), clock.instant());
                published++;
            } catch (RuntimeException ex) {
                eventRepository.recordPublishFailure(event.eventId());
                metrics.recordPublishFailed(event.eventType());
                log.warn("Publishing event {} failed on attempt {} ({}: {}); will retry on a later tick",
                        event.eventId(), event.publishAttempts() + 1, ex.getClass().getSimpleName(), ex.getMessage());
                break;
            }
        }
        if (published > 0) {
            log.info("Relayed {} event(s) to RabbitMQ", published);
        }
    }
}
