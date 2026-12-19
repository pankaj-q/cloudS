package com.instanceguard.contracts.event;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.time.Instant;
import java.util.UUID;

/**
 * A security signal emitted by a monitored instance (agent or simulator).
 *
 * <p>Serialized form (JSON):
 * <pre>{@code
 * {
 *   "eventId": "2f1c...",
 *   "instanceId": "i-sim-01",
 *   "type": "PORT_SCAN",
 *   "occurredAt": "2026-12-20T10:15:30Z",
 *   "schemaVersion": 1,
 *   "payload": { ... }
 * }
 * }</pre>
 *
 * <p>{@code type} is the Jackson discriminator: deserializing into {@code SecurityEvent} yields
 * the matching subtype and payload record. {@code eventId} is the idempotency key.
 */
@JsonTypeInfo(
        use = JsonTypeInfo.Id.NAME,
        include = JsonTypeInfo.As.EXISTING_PROPERTY,
        property = "type",
        visible = true
)
@JsonSubTypes({
        @JsonSubTypes.Type(value = PortScanEvent.class, name = "PORT_SCAN"),
        @JsonSubTypes.Type(value = AuthLogEvent.class, name = "AUTH_LOG"),
        @JsonSubTypes.Type(value = PackageInventoryEvent.class, name = "PACKAGE_INVENTORY"),
        @JsonSubTypes.Type(value = ConfigSnapshotEvent.class, name = "CONFIG_SNAPSHOT")
})
public sealed interface SecurityEvent
        permits PortScanEvent, AuthLogEvent, PackageInventoryEvent, ConfigSnapshotEvent {

    UUID eventId();

    String instanceId();

    SecurityEventType type();

    Instant occurredAt();

    int schemaVersion();

    EventPayload payload();
}
