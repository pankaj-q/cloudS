package com.instanceguard.detector.rules;

import com.instanceguard.contracts.event.ConfigSnapshotEvent;
import com.instanceguard.contracts.event.SecurityEvent;
import com.instanceguard.contracts.problem.RuleCode;
import com.instanceguard.contracts.problem.Severity;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SSH daemon configuration that weakens credential defenses: root login or password
 * authentication. One problem per instance ({@code dedupe_key = ssh-config}); the default MEDIUM
 * escalates to HIGH when both insecure options are enabled.
 */
@Component
public class InsecureSshConfigRule implements DetectorRule {

    @Override
    public RuleCode code() {
        return RuleCode.INSECURE_SSH_CONFIG;
    }

    @Override
    public List<DetectedProblem> evaluate(SecurityEvent event, RuleContext context) {
        if (!(event instanceof ConfigSnapshotEvent snapshot) || snapshot.payload() == null) {
            return List.of();
        }
        boolean rootLogin = Boolean.TRUE.equals(snapshot.payload().sshRootLoginPermitted());
        boolean passwordAuth = Boolean.TRUE.equals(snapshot.payload().sshPasswordAuthentication());
        if (!rootLogin && !passwordAuth) {
            return List.of();
        }

        Severity severity = rootLogin && passwordAuth
                ? higher(context.defaultSeverity(), Severity.HIGH)
                : context.defaultSeverity();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("sshRootLoginPermitted", rootLogin);
        details.put("sshPasswordAuthentication", passwordAuth);
        if (snapshot.payload().diskEncrypted() != null) {
            details.put("diskEncrypted", snapshot.payload().diskEncrypted());
        }
        return List.of(finding(context, "ssh-config", severity, event, details));
    }

    private static Severity higher(Severity first, Severity second) {
        return first.ordinal() >= second.ordinal() ? first : second;
    }
}
