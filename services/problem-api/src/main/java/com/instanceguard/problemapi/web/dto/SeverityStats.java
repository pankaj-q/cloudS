package com.instanceguard.problemapi.web.dto;

import com.instanceguard.contracts.problem.Severity;

/** Severity row of the dashboard statistics chart; every severity is present (zeros included). */
public record SeverityStats(
        Severity severity,
        long open,
        long resolved,
        long dismissed,
        long total
) {

    public static SeverityStats empty(Severity severity) {
        return new SeverityStats(severity, 0, 0, 0, 0);
    }
}
