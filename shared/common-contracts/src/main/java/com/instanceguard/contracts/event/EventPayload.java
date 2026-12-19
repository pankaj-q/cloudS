package com.instanceguard.contracts.event;

/**
 * Marker for the type-specific body of a {@link SecurityEvent}.
 *
 * <p>Sealed so that adding a new event type is a deliberate, compiler-checked change: every
 * switch over payloads must handle the new variant.
 */
public sealed interface EventPayload
        permits PortScanPayload, AuthLogPayload, PackageInventoryPayload, ConfigSnapshotPayload {
}
