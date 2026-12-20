package com.instanceguard.problemapi.problem;

import com.instanceguard.contracts.problem.RuleCode;
import com.instanceguard.contracts.problem.Severity;

/** Read-model row of the rule catalogue. */
public record RuleRow(
        RuleCode code,
        String title,
        String description,
        String remediation,
        Severity defaultSeverity,
        boolean enabled
) {
}
