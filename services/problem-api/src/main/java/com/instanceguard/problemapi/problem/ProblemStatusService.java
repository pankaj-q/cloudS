package com.instanceguard.problemapi.problem;

import com.instanceguard.contracts.problem.ProblemStatus;
import com.instanceguard.problemapi.metrics.ProblemApiMetrics;
import com.instanceguard.problemapi.validation.FieldViolation;
import com.instanceguard.problemapi.validation.RequestValidationException;
import com.instanceguard.problemapi.web.dto.StatusChangeRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Applies status transitions ({@code OPEN -> RESOLVED|DISMISSED}) with optimistic locking.
 *
 * <p>The database write and the audit-trail insert share one transaction. Concurrency is
 * resolved by {@code WHERE version = :expectedVersion AND status = 'OPEN'}: a stale
 * {@code If-Match} becomes {@code 412}, a terminal-state request becomes {@code 409}, and a race
 * between two admins yields one success and one {@code 412}.
 */
@Service
public class ProblemStatusService {

    private static final Logger log = LoggerFactory.getLogger(ProblemStatusService.class);
    private static final Pattern IF_MATCH_VERSION = Pattern.compile("^\"(\\d+)\"$");
    private static final int MAX_NOTE_LENGTH = 1000;
    private static final String IF_MATCH_MESSAGE =
            "must be the problem's version in double quotes, e.g. \"3\"";

    private final ProblemCommandRepository commandRepository;
    private final ProblemApiMetrics metrics;
    private final Clock clock;

    public ProblemStatusService(ProblemCommandRepository commandRepository,
                                ProblemApiMetrics metrics,
                                Clock clock) {
        this.commandRepository = commandRepository;
        this.metrics = metrics;
        this.clock = clock;
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public StatusChangeResult changeStatus(UUID problemId,
                                           String ifMatchHeader,
                                           StatusChangeRequest request,
                                           UUID actorId) {
        long expectedVersion = parseIfMatch(ifMatchHeader);
        ProblemStatus target = validateTarget(request == null ? null : request.status());
        String note = normalizeNote(request == null ? null : request.note());

        ProblemLifecycleRow current = commandRepository.findLifecycle(problemId)
                .orElseThrow(() -> new ProblemNotFoundException(problemId));
        if (current.version() != expectedVersion) {
            throw new PreconditionFailedException(current.version(), expectedVersion);
        }
        if (current.status() != ProblemStatus.OPEN) {
            throw new InvalidTransitionException(current.status(), target);
        }

        Instant now = clock.instant();
        int updated = commandRepository.updateStatus(problemId, expectedVersion, target, actorId, note, now);
        if (updated == 0) {
            // The row changed between the read and the conditional UPDATE: classify the conflict.
            ProblemLifecycleRow latest = commandRepository.findLifecycle(problemId)
                    .orElseThrow(() -> new ProblemNotFoundException(problemId));
            if (latest.version() != expectedVersion) {
                throw new PreconditionFailedException(latest.version(), expectedVersion);
            }
            throw new InvalidTransitionException(latest.status(), target);
        }

        commandRepository.insertTransition(problemId, ProblemStatus.OPEN, target, actorId, note, now);
        metrics.statusChanged(target);
        log.info("Problem {} transitioned OPEN -> {} by user {}", problemId, target, actorId);
        return new StatusChangeResult(problemId, ProblemStatus.OPEN, target, expectedVersion + 1);
    }

    private static long parseIfMatch(String header) {
        if (header == null || header.isBlank()) {
            throw new PreconditionRequiredException();
        }
        Matcher matcher = IF_MATCH_VERSION.matcher(header.trim());
        if (!matcher.matches()) {
            throw new RequestValidationException(List.of(new FieldViolation("If-Match", IF_MATCH_MESSAGE)));
        }
        try {
            return Long.parseLong(matcher.group(1));
        } catch (NumberFormatException ex) {
            throw new RequestValidationException(List.of(new FieldViolation("If-Match", IF_MATCH_MESSAGE)));
        }
    }

    private static ProblemStatus validateTarget(ProblemStatus target) {
        if (target == null) {
            throw new RequestValidationException(List.of(new FieldViolation("status", "must be RESOLVED or DISMISSED")));
        }
        if (target == ProblemStatus.OPEN) {
            throw new RequestValidationException(List.of(new FieldViolation("status", "must be RESOLVED or DISMISSED")));
        }
        return target;
    }

    private static String normalizeNote(String note) {
        if (note == null) {
            return null;
        }
        String trimmed = note.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > MAX_NOTE_LENGTH) {
            throw new RequestValidationException(
                    List.of(new FieldViolation("note", "must be at most " + MAX_NOTE_LENGTH + " characters")));
        }
        return trimmed;
    }
}
