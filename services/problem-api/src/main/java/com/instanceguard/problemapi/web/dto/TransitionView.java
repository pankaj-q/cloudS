package com.instanceguard.problemapi.web.dto;

import com.instanceguard.contracts.problem.ProblemStatus;

import java.time.Instant;
import java.util.UUID;

/** One audit-trail entry in a problem's detail timeline. */
public record TransitionView(
        long id,
        ProblemStatus fromStatus,
        ProblemStatus toStatus,
        UUID actorId,
        String actorUsername,
        String note,
        Instant createdAt
) {
}
