package com.instanceguard.problemapi.web.dto;

import com.instanceguard.contracts.instance.InstanceView;
import com.instanceguard.contracts.problem.ProblemStatus;
import com.instanceguard.contracts.problem.RuleCode;
import com.instanceguard.contracts.problem.Severity;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Full problem view: snapshot copy from the problem row plus joined rule metadata, evidence,
 * audit timeline, and enriched instance metadata. When ingestion cannot be reached the payload
 * still succeeds with {@code instance = null} and {@code instanceLookupDegraded = true}.
 */
public record ProblemDetailResponse(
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
        JsonNode evidence,
        int occurrenceCount,
        Instant firstSeenAt,
        Instant lastSeenAt,
        Instant closedAt,
        UUID closedById,
        String closedByUsername,
        String resolutionNote,
        long version,
        Instant createdAt,
        Instant updatedAt,
        InstanceView instance,
        boolean instanceLookupDegraded,
        List<TransitionView> transitions
) {

    public ProblemDetailResponse {
        transitions = transitions == null ? List.of() : List.copyOf(transitions);
    }
}
