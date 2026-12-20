package com.instanceguard.detector.metrics;

import com.instanceguard.contracts.event.SecurityEventType;
import com.instanceguard.contracts.problem.RuleCode;
import com.instanceguard.contracts.problem.Severity;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/** Detector metrics documented in plan.md §9 (names/tags are an operational contract). */
@Component
public class DetectorMetrics {

    private final MeterRegistry registry;

    public DetectorMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void recordProcessed(SecurityEventType type, String outcome) {
        Counter.builder("instanceguard.events.processed")
                .description("Events handled by the detector, by type and outcome")
                .tags("type", type.name(), "outcome", outcome)
                .register(registry)
                .increment();
    }

    public void recordProblemChanged(RuleCode rule, Severity severity, boolean created) {
        Counter.builder("instanceguard.problems.changed")
                .description("Problems created or refreshed by the detector")
                .tags("rule", rule.name(), "severity", severity.name(), "action", created ? "created" : "updated")
                .register(registry)
                .increment();
    }

    public void recordRuleDuration(RuleCode rule, long nanos) {
        Timer.builder("instanceguard.detection.duration")
                .description("Time spent evaluating one detection rule")
                .tag("rule", rule.name())
                .register(registry)
                .record(nanos, TimeUnit.NANOSECONDS);
    }

    public void recordDlq(String reason) {
        Counter.builder("instanceguard.dlq.messages")
                .description("Messages routed to the detector dead-letter queue")
                .tag("reason", reason)
                .register(registry)
                .increment();
    }
}
