package com.instanceguard.problemapi.problem;

import com.instanceguard.contracts.problem.ProblemStatus;
import com.instanceguard.contracts.problem.RuleCode;
import com.instanceguard.contracts.problem.Severity;

import java.time.Instant;
import java.util.UUID;

/** Read-model row for a problem detail; {@code evidence} is the raw JSONB text. */
public record ProblemDetailRow(
        UUID id,
        String instanceId,
        RuleCode ruleCode,
        String ruleTitle,
        Severity severity,
        ProblemStatus status,
        String dedupeKey,
        String title,
        String description,
        String remediation,
        String evidence,
        int occurrenceCount,
        Instant firstSeenAt,
        Instant lastSeenAt,
        Instant closedAt,
        UUID closedById,
        String closedByUsername,
        String resolutionNote,
        long version,
        Instant createdAt,
        Instant updatedAt
) {
}
