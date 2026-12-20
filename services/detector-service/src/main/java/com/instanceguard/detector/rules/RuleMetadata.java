package com.instanceguard.detector.rules;

import com.instanceguard.contracts.problem.RuleCode;
import com.instanceguard.contracts.problem.Severity;

/**
 * Display metadata for a detector rule, loaded from {@code detector.rules}. Rule logic lives in
 * code (the strategy beans keyed by {@link #code()}); this record carries the operational
 * configuration and copy that the problem row stores.
 */
public record RuleMetadata(
        RuleCode code,
        String title,
        String description,
        String remediation,
        Severity defaultSeverity,
        boolean enabled
) {
}
