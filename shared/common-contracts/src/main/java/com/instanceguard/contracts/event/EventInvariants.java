package com.instanceguard.contracts.event;

/** Package-private invariants shared by the {@link SecurityEvent} records. */
final class EventInvariants {

    private EventInvariants() {
    }

    static void requireType(SecurityEventType actual, SecurityEventType expected) {
        if (actual != null && actual != expected) {
            throw new IllegalArgumentException("type must be " + expected + " for this event record");
        }
    }
}
