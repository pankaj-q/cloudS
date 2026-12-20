package com.instanceguard.detector.service;

import com.instanceguard.contracts.event.SecurityEvent;
import com.instanceguard.detector.metrics.DetectorMetrics;
import com.instanceguard.detector.persistence.ProblemRepository;
import com.instanceguard.detector.persistence.ProblemUpsertResult;
import com.instanceguard.detector.persistence.ProcessedEventRepository;
import com.instanceguard.detector.rules.DetectedProblem;
import com.instanceguard.detector.rules.RuleEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Transactional unit of work per event: claim the event in {@code processed_events}, evaluate the
 * enabled rules, upsert every finding, and stamp {@code problems_affected} on the claim — all in
 * one PostgreSQL transaction. Either every write commits or none does.
 */
@Service
public class EventProcessor {

    private static final Logger log = LoggerFactory.getLogger(EventProcessor.class);

    private final ProcessedEventRepository processedEventRepository;
    private final RuleEngine ruleEngine;
    private final ProblemRepository problemRepository;
    private final DetectorMetrics metrics;

    public EventProcessor(ProcessedEventRepository processedEventRepository,
                          RuleEngine ruleEngine,
                          ProblemRepository problemRepository,
                          DetectorMetrics metrics) {
        this.processedEventRepository = processedEventRepository;
        this.ruleEngine = ruleEngine;
        this.problemRepository = problemRepository;
        this.metrics = metrics;
    }

    @Transactional
    public ProcessResult process(SecurityEvent event) {
        boolean claimed = processedEventRepository.insertIfAbsent(event.eventId(), event.type().name());
        if (!claimed) {
            return new ProcessResult(event.eventId(), event.type(), true, 0);
        }

        List<DetectedProblem> findings = ruleEngine.evaluate(event);
        for (DetectedProblem finding : findings) {
            ProblemUpsertResult result = problemRepository.upsert(event.instanceId(), finding);
            metrics.recordProblemChanged(finding.ruleCode(), finding.severity(), result.created());
            log.debug("Problem {} {} rule={} instance={} severity={}",
                    result.problemId(), result.created() ? "created" : "refreshed",
                    finding.ruleCode(), event.instanceId(), finding.severity());
        }
        processedEventRepository.updateProblemsAffected(event.eventId(), findings.size());

        return new ProcessResult(event.eventId(), event.type(), false, findings.size());
    }
}
