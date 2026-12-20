package com.instanceguard.problemapi.problem;

import com.instanceguard.contracts.problem.ProblemStatus;
import com.instanceguard.contracts.problem.RuleCode;
import com.instanceguard.contracts.problem.Severity;

import java.time.Instant;

/**
 * Validated, immutable parameters of a problem list query. {@code from} and {@code to} are
 * inclusive bounds on {@code last_seen_at}; {@code page} is zero-based.
 */
public record ProblemListFilter(
        ProblemStatus status,
        Severity severity,
        RuleCode ruleCode,
        String instanceId,
        String q,
        Instant from,
        Instant to,
        int page,
        int size,
        SortField sortField,
        boolean ascending
) {

    public long offset() {
        return (long) page * size;
    }
}
