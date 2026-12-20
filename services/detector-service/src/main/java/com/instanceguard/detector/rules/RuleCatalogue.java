package com.instanceguard.detector.rules;

import com.instanceguard.contracts.problem.RuleCode;
import com.instanceguard.contracts.problem.Severity;
import com.instanceguard.detector.persistence.RuleRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * In-memory view of enabled rows in {@code detector.rules}. Loaded lazily on first use (a
 * database failure here propagates so the event is retried) and refreshed periodically; a failed
 * refresh keeps the previous catalogue so a transient database blip never disables detection.
 */
@Component
public class RuleCatalogue {

    private static final Logger log = LoggerFactory.getLogger(RuleCatalogue.class);

    private final RuleRepository ruleRepository;
    private final AtomicReference<Map<RuleCode, RuleMetadata>> cache = new AtomicReference<>();

    public RuleCatalogue(RuleRepository ruleRepository) {
        this.ruleRepository = ruleRepository;
    }

    public Map<RuleCode, RuleMetadata> enabledRules() {
        Map<RuleCode, RuleMetadata> current = cache.get();
        if (current == null) {
            current = load();
            cache.set(current);
        }
        return current;
    }

    @Scheduled(fixedDelayString = "${app.detector.rules-refresh-interval:30s}")
    public void refresh() {
        try {
            cache.set(load());
        } catch (RuntimeException ex) {
            log.warn("Could not refresh detector.rules; keeping the previous catalogue: {}", ex.getMessage());
        }
    }

    private Map<RuleCode, RuleMetadata> load() {
        Map<RuleCode, RuleMetadata> enabled = new LinkedHashMap<>();
        for (RuleRepository.RuleRow row : ruleRepository.findAll()) {
            RuleCode code;
            Severity defaultSeverity;
            try {
                code = RuleCode.valueOf(row.code());
                defaultSeverity = Severity.valueOf(row.defaultSeverity());
            } catch (IllegalArgumentException | NullPointerException ex) {
                log.warn("Skipping detector.rules row with unknown code or severity: code={} severity={}",
                        row.code(), row.defaultSeverity());
                continue;
            }
            if (row.enabled()) {
                enabled.put(code, new RuleMetadata(
                        code, row.title(), row.description(), row.remediation(), defaultSeverity, true));
            }
        }
        return Collections.unmodifiableMap(enabled);
    }
}
