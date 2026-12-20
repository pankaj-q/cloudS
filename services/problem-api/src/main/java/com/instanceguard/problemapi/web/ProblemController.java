package com.instanceguard.problemapi.web;

import com.instanceguard.contracts.security.JwtContract;
import com.instanceguard.problemapi.problem.ProblemListFilter;
import com.instanceguard.problemapi.problem.ProblemQueryParser;
import com.instanceguard.problemapi.problem.ProblemReadService;
import com.instanceguard.problemapi.problem.ProblemStatusService;
import com.instanceguard.problemapi.web.dto.ProblemDetailResponse;
import com.instanceguard.problemapi.web.dto.ProblemPage;
import com.instanceguard.problemapi.web.dto.ProblemStatsResponse;
import com.instanceguard.problemapi.web.dto.StatusChangeRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Problem browsing and lifecycle endpoints. Role checks happen both in the security filter
 * chain and on the service methods ({@code @PreAuthorize}).
 */
@RestController
@RequestMapping("/api/v1/problems")
public class ProblemController {

    private final ProblemReadService readService;
    private final ProblemStatusService statusService;

    public ProblemController(ProblemReadService readService, ProblemStatusService statusService) {
        this.readService = readService;
        this.statusService = statusService;
    }

    @GetMapping
    public ProblemPage list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String severity,
            @RequestParam(required = false) String ruleCode,
            @RequestParam(required = false) String instanceId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String size,
            @RequestParam(required = false) String sort) {
        ProblemListFilter filter = ProblemQueryParser.parse(
                status, severity, ruleCode, instanceId, q, from, to, page, size, sort);
        return readService.list(filter);
    }

    @GetMapping("/stats")
    public ProblemStatsResponse stats() {
        return readService.stats();
    }

    @GetMapping("/{id}")
    public ProblemDetailResponse detail(
            @PathVariable UUID id,
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization) {
        return readService.detail(id, authorization);
    }

    @PatchMapping("/{id}/status")
    public ProblemDetailResponse changeStatus(
            @PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody StatusChangeRequest request) {
        UUID actorId = UUID.fromString(jwt.getClaimAsString(JwtContract.CLAIM_USER_ID));
        statusService.changeStatus(id, ifMatch, request, actorId);
        return readService.detail(id, authorization);
    }
}
