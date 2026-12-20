package com.instanceguard.detector.rules;

import com.instanceguard.contracts.event.PortExposure;
import com.instanceguard.contracts.event.PortScanEvent;
import com.instanceguard.contracts.event.SecurityEvent;
import com.instanceguard.contracts.problem.RuleCode;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Management and database ports reachable from the whole internet. Each exposed port is its own
 * problem ({@code dedupe_key = port:<port>}); SSH is owned by {@link SshOpenToWorldRule}.
 */
@Component
public class SensitivePortExposedRule implements DetectorRule {

    static final Set<Integer> SENSITIVE_PORTS = Set.of(3389, 3306, 5432, 6379, 27017);

    @Override
    public RuleCode code() {
        return RuleCode.SENSITIVE_PORT_EXPOSED;
    }

    @Override
    public List<DetectedProblem> evaluate(SecurityEvent event, RuleContext context) {
        if (!(event instanceof PortScanEvent scan) || scan.payload() == null || scan.payload().ports() == null) {
            return List.of();
        }
        // Insertion-ordered so findings follow the scan order and repeated ports collapse.
        Map<Integer, PortExposure> exposed = new LinkedHashMap<>();
        for (PortExposure exposure : scan.payload().ports()) {
            if (exposure != null
                    && SENSITIVE_PORTS.contains(exposure.port())
                    && NetworkExposure.isWorldOpen(exposure.cidr())) {
                exposed.putIfAbsent(exposure.port(), exposure);
            }
        }
        if (exposed.isEmpty()) {
            return List.of();
        }
        List<DetectedProblem> findings = new ArrayList<>(exposed.size());
        for (Map.Entry<Integer, PortExposure> entry : exposed.entrySet()) {
            PortExposure exposure = entry.getValue();
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("port", entry.getKey());
            details.put("protocol", exposure.protocol() == null ? null : exposure.protocol().name());
            details.put("cidr", exposure.cidr().trim());
            findings.add(finding(context, "port:" + entry.getKey(), context.defaultSeverity(), event, details));
        }
        return findings;
    }
}
