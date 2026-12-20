package com.instanceguard.problemapi.web.dto;

import com.instanceguard.contracts.problem.ProblemStatus;
import com.instanceguard.contracts.problem.Severity;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Aggregate counts for the dashboard cards and severity chart. {@code byStatus} always contains
 * OPEN, RESOLVED, and DISMISSED; {@code bySeverity} always contains CRITICAL, HIGH, MEDIUM, LOW.
 */
public record ProblemStatsResponse(
        long total,
        Map<ProblemStatus, Long> byStatus,
        List<SeverityStats> bySeverity
) {

    public ProblemStatsResponse {
        byStatus = byStatus == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(byStatus));
        bySeverity = bySeverity == null ? List.of() : List.copyOf(bySeverity);
    }

    public static ProblemStatsResponse from(List<SeverityStats> presentRows) {
        Map<Severity, SeverityStats> bySeverity = new LinkedHashMap<>();
        for (SeverityStats row : presentRows) {
            bySeverity.put(row.severity(), row);
        }
        List<SeverityStats> ordered = new java.util.ArrayList<>();
        Severity[] values = Severity.values();
        for (int i = values.length - 1; i >= 0; i--) {
            ordered.add(bySeverity.getOrDefault(values[i], SeverityStats.empty(values[i])));
        }

        long open = 0;
        long resolved = 0;
        long dismissed = 0;
        for (SeverityStats row : ordered) {
            open += row.open();
            resolved += row.resolved();
            dismissed += row.dismissed();
        }
        Map<ProblemStatus, Long> byStatus = new LinkedHashMap<>();
        byStatus.put(ProblemStatus.OPEN, open);
        byStatus.put(ProblemStatus.RESOLVED, resolved);
        byStatus.put(ProblemStatus.DISMISSED, dismissed);
        return new ProblemStatsResponse(open + resolved + dismissed, byStatus, ordered);
    }
}
