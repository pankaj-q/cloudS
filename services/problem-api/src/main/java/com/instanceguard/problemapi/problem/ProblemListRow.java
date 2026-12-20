package com.instanceguard.problemapi.problem;

import com.instanceguard.contracts.problem.ProblemStatus;
import com.instanceguard.contracts.problem.RuleCode;
import com.instanceguard.contracts.problem.Severity;

import java.time.Instant;
import java.util.UUID;

/** Read-model row for one problem in the paginated list. */
public record ProblemListRow(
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
