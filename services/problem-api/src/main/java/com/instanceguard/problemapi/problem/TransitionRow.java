package com.instanceguard.problemapi.problem;

import com.instanceguard.contracts.problem.ProblemStatus;

import java.time.Instant;
import java.util.UUID;

/** Read-model row for one audit-trail entry of a problem. */
public record TransitionRow(
        long id,
        ProblemStatus fromStatus,
        ProblemStatus toStatus,
        UUID actorId,
        String actorUsername,
        String note,
        Instant createdAt
) {
}
