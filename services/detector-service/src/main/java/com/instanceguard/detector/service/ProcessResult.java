package com.instanceguard.detector.service;

import com.instanceguard.contracts.event.SecurityEventType;

import java.util.UUID;

/**
 * Result of processing one event.
 *
 * @param eventId           processed event id
 * @param eventType         event type
 * @param duplicate         {@code true} when the event had already been processed (idempotent replay)
 * @param problemsAffected  number of problems upserted by this event (0 for duplicates)
 */
public record ProcessResult(UUID eventId, SecurityEventType eventType, boolean duplicate, int problemsAffected) {
}
