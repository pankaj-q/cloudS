package com.instanceguard.detector.rules;

import com.instanceguard.contracts.event.PortExposure;
import com.instanceguard.contracts.event.PortScanEvent;
import com.instanceguard.contracts.event.SecurityEvent;
import com.instanceguard.contracts.problem.RuleCode;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** SSH (22/tcp or 22/udp) reachable from {@code 0.0.0.0/0} or {@code ::/0}. */
@Component
public class SshOpenToWorldRule implements DetectorRule {

    static final int SSH_PORT = 22;

    @Override
    public RuleCode code() {
        return RuleCode.SSH_OPEN_TO_WORLD;
    }

    @Override
    public List<DetectedProblem> evaluate(SecurityEvent event, RuleContext context) {
        if (!(event instanceof PortScanEvent scan) || scan.payload() == null || scan.payload().ports() == null) {
            return List.of();
        }
        for (PortExposure exposure : scan.payload().ports()) {
            if (exposure != null && exposure.port() == SSH_PORT && NetworkExposure.isWorldOpen(exposure.cidr())) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("port", SSH_PORT);
                details.put("protocol", exposure.protocol() == null ? null : exposure.protocol().name());
                details.put("cidr", exposure.cidr().trim());
                return List.of(finding(context, "port:" + SSH_PORT, context.defaultSeverity(), event, details));
            }
        }
        return List.of();
    }
}
