package com.instanceguard.problemapi.problem;

import com.instanceguard.contracts.problem.Severity;

/** Aggregate counts for one severity from the stats query. */
public record SeverityCountRow(Severity severity, long open, long resolved, long dismissed) {
}
