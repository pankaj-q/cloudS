package com.instanceguard.ingestion.metrics;

import com.instanceguard.ingestion.persistence.EventRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class MetricsConfig {

    /**
     * Backlog of events committed to PostgreSQL but not yet confirmed by RabbitMQ. Sustained
     * growth means the broker or relay is unhealthy.
     */
    @Bean
    public Gauge outboxUnpublishedGauge(EventRepository eventRepository, MeterRegistry registry) {
        return Gauge.builder("instanceguard.outbox.unpublished",
                        eventRepository, repository -> (double) repository.countUnpublished())
                .description("Events stored in the ingestion outbox that have not been confirmed by RabbitMQ")
                .register(registry);
    }
}
