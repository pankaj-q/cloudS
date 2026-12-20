package com.instanceguard.problemapi.client;

import com.instanceguard.contracts.instance.InstanceView;

import java.util.Objects;

/**
 * Result of enriching a problem with instance metadata from ingestion-service.
 *
 * @param instance the metadata, or {@code null} when unavailable or not found
 * @param degraded {@code true} when ingestion could not be reached or answered unexpectedly;
 *                 {@code false} for a successful lookup (including a genuine 404)
 */
public record InstanceLookup(InstanceView instance, boolean degraded) {

    public static InstanceLookup found(InstanceView instance) {
        return new InstanceLookup(Objects.requireNonNull(instance, "instance"), false);
    }

    /** The call succeeded but ingestion does not know this instance id. */
    public static InstanceLookup notFound() {
        return new InstanceLookup(null, false);
    }

    /** The call failed (timeout, 5xx, auth failure, or the circuit breaker is open). */
    public static InstanceLookup fallback() {
        return new InstanceLookup(null, true);
    }
}
