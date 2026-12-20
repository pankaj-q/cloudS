package com.instanceguard.detector.rules;

import com.instanceguard.contracts.event.SecurityEvent;
import com.instanceguard.contracts.problem.RuleCode;
import com.instanceguard.detector.metrics.DetectorMetrics;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Runs all enabled rule strategies against one event. Rules are evaluated in stable
 * {@link RuleCode} order and each rule's evaluation time is recorded in the detection timer.
 * A rule that throws aborts the event transaction so the message is retried or dead-lettered
 * rather than silently skipped.
 */
@Service
public class RuleEngine {

    private final List<DetectorRule> rules;
    private final RuleCatalogue catalogue;
    private final DetectorMetrics metrics;

    public RuleEngine(List<DetectorRule> rules, RuleCatalogue catalogue, DetectorMetrics metrics) {
        this.rules = rules.stream()
                .sorted(Comparator.comparingInt(rule -> rule.code().ordinal()))
                .toList();
        this.catalogue = catalogue;
        this.metrics = metrics;
    }

    public List<DetectedProblem> evaluate(SecurityEvent event) {
        Map<RuleCode, RuleMetadata> enabled = catalogue.enabledRules();
        List<DetectedProblem> findings = new ArrayList<>();
        for (DetectorRule rule : rules) {
            RuleMetadata metadata = enabled.get(rule.code());
            if (metadata == null) {
                continue;
            }
            long startedNanos = System.nanoTime();
            try {
                findings.addAll(rule.evaluate(event, new RuleContext(metadata)));
            } finally {
                metrics.recordRuleDuration(rule.code(), System.nanoTime() - startedNanos);
            }
        }
        return List.copyOf(findings);
    }
}
