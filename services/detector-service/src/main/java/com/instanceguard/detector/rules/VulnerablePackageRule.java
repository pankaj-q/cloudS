package com.instanceguard.detector.rules;

import com.instanceguard.contracts.event.InstalledPackage;
import com.instanceguard.contracts.event.PackageInventoryEvent;
import com.instanceguard.contracts.event.SecurityEvent;
import com.instanceguard.contracts.problem.RuleCode;
import com.instanceguard.contracts.problem.Severity;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Installed packages whose highest known advisory is HIGH or CRITICAL. Each package is its own
 * problem ({@code dedupe_key = package:<name>}); the problem severity reflects the advisory
 * severity, escalating from HIGH to CRITICAL as worse advisories are observed.
 */
@Component
public class VulnerablePackageRule implements DetectorRule {

    @Override
    public RuleCode code() {
        return RuleCode.VULNERABLE_PACKAGE;
    }

    @Override
    public List<DetectedProblem> evaluate(SecurityEvent event, RuleContext context) {
        if (!(event instanceof PackageInventoryEvent inventory)
                || inventory.payload() == null
                || inventory.payload().packages() == null) {
            return List.of();
        }
        Map<String, DetectedProblem> findings = new LinkedHashMap<>();
        for (InstalledPackage installed : inventory.payload().packages()) {
            if (installed == null || installed.name() == null || installed.name().isBlank()) {
                continue;
            }
            Severity severity = installed.maxCveSeverity();
            if (severity != Severity.HIGH && severity != Severity.CRITICAL) {
                continue;
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("package", installed.name());
            details.put("installedVersion", installed.version());
            if (installed.latestVersion() != null) {
                details.put("latestVersion", installed.latestVersion());
            }
            details.put("cveIds", List.copyOf(installed.cveIds()));
            details.put("maxCveSeverity", severity.name());
            findings.putIfAbsent(installed.name(), finding(
                    context, "package:" + installed.name(), severity, event, details));
        }
        return new ArrayList<>(findings.values());
    }
}
