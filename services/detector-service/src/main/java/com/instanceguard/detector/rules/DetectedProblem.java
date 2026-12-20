package com.instanceguard.detector.rules;

import com.instanceguard.contracts.problem.RuleCode;
import com.instanceguard.contracts.problem.Severity;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One finding produced by a rule. It is not yet a problem row: the processor upserts it against
 * the partial unique index (dedupe key) together with the {@code processed_events} idempotency
 * row in a single transaction.
 *
 * @param ruleCode    rule that produced the finding
 * @param dedupeKey   stable identity of this finding within (instance, rule) while OPEN
 * @param severity    resolved severity (may be escalated above the rule default)
 * @param title       problem title from the rule catalogue
 * @param description problem description from the rule catalogue
 * @param remediation remediation guidance from the rule catalogue
 * @param evidence    JSON-serializable snapshot proving the finding
 * @param seenAt      when the triggering event occurred
 */
public record DetectedProblem(
        RuleCode ruleCode,
        String dedupeKey,
        Severity severity,
        String title,
        String description,
        String remediation,
        Map<String, Object> evidence,
        Instant seenAt
) {

    public DetectedProblem {
        if (ruleCode == null || dedupeKey == null || dedupeKey.isBlank()
                || severity == null || title == null || title.isBlank()
                || description == null || remediation == null || seenAt == null) {
            throw new IllegalArgumentException("DetectedProblem is missing required fields");
        }
        evidence = evidence == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(evidence));
    }
}
