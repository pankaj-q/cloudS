package com.instanceguard.contracts.messaging;

import com.instanceguard.contracts.event.SecurityEventType;

import java.util.Locale;

/**
 * RabbitMQ topology shared by the producer (ingestion) and the consumer (detector).
 *
 * <pre>
 * instanceguard.events (topic, durable)  ──event.#──▶  detector.events (durable)
 *                                                        │ x-dead-letter-exchange = instanceguard.dlx
 *                                                        ▼ (poison / retries exhausted)
 * instanceguard.dlx (direct, durable)    ──detector.events.dlq──▶  detector.events.dlq
 * </pre>
 */
public final class EventMessaging {

    public static final String EVENTS_EXCHANGE = "instanceguard.events";
    public static final String EVENTS_QUEUE = "detector.events";
    public static final String EVENTS_ROUTING_KEY_PATTERN = "event.#";
    public static final String EVENTS_ROUTING_KEY_PREFIX = "event.";

    public static final String DEAD_LETTER_EXCHANGE = "instanceguard.dlx";
    public static final String DEAD_LETTER_QUEUE = "detector.events.dlq";
    public static final String DEAD_LETTER_ROUTING_KEY = "detector.events.dlq";

    /** Header set on messages republished to the DLQ by the detector's recoverer. */
    public static final String FAILURE_HEADER = "x-instanceguard-failure";

    private EventMessaging() {
    }

    /** Example: {@code PORT_SCAN} → {@code event.port_scan}. */
    public static String routingKeyFor(SecurityEventType type) {
        return routingKeyFor(type.name());
    }

    /** Example: {@code PORT_SCAN} → {@code event.port_scan}. */
    public static String routingKeyFor(String eventType) {
        return EVENTS_ROUTING_KEY_PREFIX + eventType.toLowerCase(Locale.ROOT);
    }
}
