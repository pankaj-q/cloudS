package com.instanceguard.problemapi.problem;

import com.instanceguard.contracts.problem.Severity;
import com.instanceguard.problemapi.client.InstanceClient;
import com.instanceguard.problemapi.client.InstanceLookup;
import com.instanceguard.problemapi.web.dto.ProblemDetailResponse;
import com.instanceguard.problemapi.web.dto.ProblemPage;
import com.instanceguard.problemapi.web.dto.ProblemStatsResponse;
import com.instanceguard.problemapi.web.dto.ProblemSummary;
import com.instanceguard.problemapi.web.dto.RuleView;
import com.instanceguard.problemapi.web.dto.SeverityStats;
import com.instanceguard.problemapi.web.dto.TransitionView;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Read side of the problem API: paginated list, detail with instance enrichment and audit
 * timeline, aggregate statistics, and the rule catalogue. Reads are not wrapped in a
 * transaction: each query is short and the remote instance lookup must not hold a database
 * connection open while waiting on HTTP.
 */
@Service
public class ProblemReadService {

    private final ProblemQueryRepository queryRepository;
    private final InstanceClient instanceClient;
    private final JsonMapper jsonMapper;

    public ProblemReadService(ProblemQueryRepository queryRepository,
                              InstanceClient instanceClient,
                              JsonMapper jsonMapper) {
        this.queryRepository = queryRepository;
        this.instanceClient = instanceClient;
        this.jsonMapper = jsonMapper;
    }

    @PreAuthorize("hasAnyRole('ADMIN', 'VIEWER')")
    public ProblemPage list(ProblemListFilter filter) {
        long total = queryRepository.count(filter);
        int totalPages = totalPages(total, filter.size());
        List<ProblemSummary> items = List.of();
        if (total > 0 && filter.offset() < total) {
            items = queryRepository.findPage(filter).stream()
                    .map(ProblemReadService::toSummary)
                    .toList();
        }
        return new ProblemPage(items, filter.page(), filter.size(), total, totalPages);
    }

    @PreAuthorize("hasAnyRole('ADMIN', 'VIEWER')")
    public ProblemDetailResponse detail(UUID id, String authorizationHeader) {
        ProblemDetailRow row = queryRepository.findDetail(id)
                .orElseThrow(() -> new ProblemNotFoundException(id));
        InstanceLookup lookup = instanceClient.lookup(row.instanceId(), authorizationHeader);
        JsonNode evidence = jsonMapper.readTree(row.evidence());
        List<TransitionView> transitions = queryRepository.findTransitions(id).stream()
                .map(ProblemReadService::toTransition)
                .toList();
        return new ProblemDetailResponse(
                row.id(),
                row.instanceId(),
                row.ruleCode(),
                row.ruleTitle(),
                row.severity(),
                row.status(),
                row.dedupeKey(),
                row.title(),
                row.description(),
                row.remediation(),
                evidence,
                row.occurrenceCount(),
                row.firstSeenAt(),
                row.lastSeenAt(),
                row.closedAt(),
                row.closedById(),
                row.closedByUsername(),
                row.resolutionNote(),
                row.version(),
                row.createdAt(),
                row.updatedAt(),
                lookup.instance(),
                lookup.degraded(),
                transitions);
    }

    @PreAuthorize("hasAnyRole('ADMIN', 'VIEWER')")
    public ProblemStatsResponse stats() {
        List<SeverityStats> rows = new ArrayList<>();
        for (SeverityCountRow row : queryRepository.findSeverityCounts()) {
            rows.add(new SeverityStats(row.severity(), row.open(), row.resolved(), row.dismissed(),
                    row.open() + row.resolved() + row.dismissed()));
        }
        return ProblemStatsResponse.from(rows);
    }

    @PreAuthorize("hasAnyRole('ADMIN', 'VIEWER')")
    public List<RuleView> rules() {
        return queryRepository.findRules().stream()
                .map(row -> new RuleView(row.code(), row.title(), row.description(), row.remediation(),
                        row.defaultSeverity(), row.enabled()))
                .toList();
    }

    private static int totalPages(long total, int size) {
        if (total <= 0) {
            return 0;
        }
        long pages = (total + size - 1) / size;
        return (int) Math.min(Integer.MAX_VALUE, pages);
    }

    private static ProblemSummary toSummary(ProblemListRow row) {
        return new ProblemSummary(
                row.id(),
                row.instanceId(),
                row.ruleCode(),
                row.ruleTitle(),
                row.severity(),
                row.status(),
                row.title(),
                row.occurrenceCount(),
                row.firstSeenAt(),
                row.lastSeenAt(),
                row.closedAt(),
                row.version());
    }

    private static TransitionView toTransition(TransitionRow row) {
        return new TransitionView(
                row.id(),
                row.fromStatus(),
                row.toStatus(),
                row.actorId(),
                row.actorUsername(),
                row.note(),
                row.createdAt());
    }
}
