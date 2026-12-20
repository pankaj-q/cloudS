package com.instanceguard.problemapi.web.dto;

import com.instanceguard.contracts.problem.ProblemStatus;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Body of {@code PATCH /api/v1/problems/{id}/status}. {@code status} must be RESOLVED or
 * DISMISSED (checked by the transition service with a field-level validation error for OPEN).
 * {@code note} is optional and stored (trimmed) as the resolution note and audit note.
 */
public record StatusChangeRequest(
        @NotNull ProblemStatus status,
        @Size(max = 1000) String note
) {
}
