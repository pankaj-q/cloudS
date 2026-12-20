package com.instanceguard.problemapi.web.dto;

import com.instanceguard.contracts.problem.ProblemStatus;
import com.instanceguard.contracts.problem.RuleCode;
import com.instanceguard.contracts.problem.Severity;

import java.time.Instant;
import java.util.UUID;

/** Row shape for the paginated problem list. */
public record ProblemSummary(
        UUID id,
        String instanceId,
        RuleCode ruleCode,
        String ruleTitle,
        Severity severity,
        ProblemStatus status,
        String title,
        int occurrenceCount,
        Instant firstSeenAt,
        Instant lastSeenAt,
        Instant closedAt,
        long version
) {
}
