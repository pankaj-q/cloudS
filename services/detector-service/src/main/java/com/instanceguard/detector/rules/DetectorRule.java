package com.instanceguard.detector.rules;

import com.instanceguard.contracts.event.SecurityEvent;
import com.instanceguard.contracts.problem.RuleCode;
import com.instanceguard.contracts.problem.Severity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Strategy for one detection rule. Implementations are stateless Spring beans discovered by
 * {@code RuleEngine}; an event may produce zero, one, or many findings for a rule. A rule returns
 * an empty list for event types it does not understand.
 */
public interface DetectorRule {

    RuleCode code();

    List<DetectedProblem> evaluate(SecurityEvent event, RuleContext context);

    /**
     * Builds a finding with the rule's catalogue copy, the event as {@code seenAt}, and the
     * triggering event id prepended to the evidence so every problem is traceable to its source.
     */
    default DetectedProblem finding(
            RuleContext context,
            String dedupeKey,
            Severity severity,
            SecurityEvent event,
            Map<String, Object> details) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("eventId", event.eventId().toString());
        evidence.putAll(details);
        return new DetectedProblem(code(), dedupeKey, severity,
                context.title(), context.description(), context.remediation(),
                evidence, event.occurredAt());
    }
}
