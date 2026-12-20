package com.instanceguard.ingestion.domain;

/** Outcome of submitting an event: newly stored, or already known (idempotent replay). */
public enum EventAcceptance {
    ACCEPTED,
    DUPLICATE
}
