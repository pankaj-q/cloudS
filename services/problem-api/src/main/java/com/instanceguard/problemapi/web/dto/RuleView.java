package com.instanceguard.problemapi.web.dto;

import com.instanceguard.contracts.problem.RuleCode;
import com.instanceguard.contracts.problem.Severity;

/** Rule catalogue entry exposed for dashboard labels and filter options. */
public record RuleView(
        RuleCode code,
        String title,
        String description,
        String remediation,
        Severity defaultSeverity,
        boolean enabled
) {
}
