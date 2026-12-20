package com.instanceguard.ingestion.web;

import com.instanceguard.ingestion.domain.EventAcceptance;

import java.util.UUID;

/**
 * Response of {@code POST /api/v1/events} (202 Accepted). The outcome is {@code ACCEPTED} when the
 * event was newly stored for publishing, {@code DUPLICATE} when the same {@code eventId} was
 * already received and nothing new was stored.
 */
public record EventAcceptedResponse(UUID eventId, EventAcceptance status) {
}
