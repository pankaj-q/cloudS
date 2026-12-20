package com.instanceguard.detector.rules;

import com.instanceguard.contracts.event.AuthLogEvent;
import com.instanceguard.contracts.event.AuthService;
import com.instanceguard.contracts.event.SecurityEvent;
import com.instanceguard.contracts.problem.RuleCode;
import com.instanceguard.contracts.problem.Severity;
import com.instanceguard.detector.config.DetectorProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Repeated failed SSH logins from one source IP against one instance. A failure counts once it
 * falls inside the sliding window (default 60 s); the threshold failure (default 5) raises a HIGH
 * problem, and reaching the escalation threshold (default 20) within the same window raises it to
 * CRITICAL. The dedupe key is {@code sourceIp:<ip>}, so ongoing attacks refresh the same OPEN
 * problem and bump its occurrence count.
 */
@Component
public class SshBruteForceRule implements DetectorRule {

    private final SlidingWindowCounter counter;
    private final DetectorProperties properties;

    public SshBruteForceRule(SlidingWindowCounter counter, DetectorProperties properties) {
        this.counter = counter;
        this.properties = properties;
    }

    @Override
    public RuleCode code() {
        return RuleCode.SSH_BRUTE_FORCE;
    }

    @Override
    public List<DetectedProblem> evaluate(SecurityEvent event, RuleContext context) {
        if (!(event instanceof AuthLogEvent auth)
                || auth.payload() == null
                || auth.occurredAt() == null
                || auth.instanceId() == null
                || auth.payload().service() != AuthService.SSH
                || auth.payload().success()
                || auth.payload().sourceIp() == null
                || auth.payload().sourceIp().isBlank()) {
            return List.of();
        }

        String sourceIp = auth.payload().sourceIp().trim();
        int failures = counter.recordAndCount(auth.instanceId() + "|" + sourceIp, auth.occurredAt());
        if (failures < properties.bruteForceThreshold()) {
            return List.of();
        }

        Severity severity = failures >= properties.bruteForceCriticalThreshold()
                ? Severity.CRITICAL
                : context.defaultSeverity();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("sourceIp", sourceIp);
        details.put("service", AuthService.SSH.name());
        details.put("failedAttempts", failures);
        details.put("windowSeconds", properties.bruteForceWindow().toSeconds());
        details.put("criticalThreshold", properties.bruteForceCriticalThreshold());
        return List.of(finding(context, "sourceIp:" + sourceIp, severity, event, details));
    }
}
