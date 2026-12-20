package com.instanceguard.ingestion.metrics;

import com.instanceguard.contracts.event.SecurityEventType;
import com.instanceguard.ingestion.domain.EventAcceptance;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * Ingestion counters. Names and tags are part of the operational contract (documented in
 * plan.md §9) because Prometheus alerts and the Grafana dashboard query them.
 */
@Component
public class EventMetrics {

    private final MeterRegistry registry;

    public EventMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void recordIngested(SecurityEventType type, EventAcceptance acceptance) {
        String outcome = acceptance == EventAcceptance.ACCEPTED ? "accepted" : "duplicate";
        Counter.builder("instanceguard.events.ingested")
                .description("Security events received by ingestion, by type and outcome")
                .tags("type", type.name(), "outcome", outcome)
                .register(registry)
                .increment();
    }

    public void recordPublishFailed(String eventType) {
        Counter.builder("instanceguard.events.publish.failed")
                .description("Outbox publish attempts that did not receive a positive RabbitMQ confirm")
                .tag("type", eventType)
                .register(registry)
                .increment();
    }
}
