package com.instanceguard.detector.rules;

import com.instanceguard.contracts.problem.Severity;

/** Rule-specific context passed to a strategy; currently the catalogue metadata. */
public record RuleContext(RuleMetadata metadata) {

    public Severity defaultSeverity() {
        return metadata.defaultSeverity();
    }

    public String title() {
        return metadata.title();
    }

    public String description() {
        return metadata.description();
    }

    public String remediation() {
        return metadata.remediation();
    }
}
