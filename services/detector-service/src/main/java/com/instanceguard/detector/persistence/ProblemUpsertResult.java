package com.instanceguard.detector.persistence;

import java.util.UUID;

/**
 * Outcome of upserting a finding into {@code detector.problems}.
 *
 * @param problemId id of the OPEN problem row (newly inserted or existing)
 * @param created   {@code true} when a new row was inserted, {@code false} when an existing OPEN
 *                  row was refreshed
 */
public record ProblemUpsertResult(UUID problemId, boolean created) {
}
