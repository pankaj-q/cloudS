package com.instanceguard.problemapi.problem;

import com.instanceguard.contracts.event.EventSchema;
import com.instanceguard.contracts.problem.ProblemStatus;
import com.instanceguard.contracts.problem.RuleCode;
import com.instanceguard.contracts.problem.Severity;
import com.instanceguard.problemapi.validation.FieldViolation;
import com.instanceguard.problemapi.validation.RequestValidationException;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Parses and validates the raw query-string parameters of {@code GET /api/v1/problems}. Keeping
 * the parameters as strings until here lets us report every invalid field at once as
 * {@code 400 VALIDATION_FAILED} with an {@code errors[]} list instead of a generic binding error.
 */
public final class ProblemQueryParser {

    public static final int DEFAULT_PAGE = 0;
    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 100;
    public static final int MAX_Q_LENGTH = 200;

    private static final Pattern INSTANCE_ID_PATTERN = Pattern.compile(EventSchema.INSTANCE_ID_REGEX);
    private static final String SORT_MESSAGE =
            "must be one of lastSeenAt, firstSeenAt, severity, createdAt, optionally followed by ,asc or ,desc";

    private ProblemQueryParser() {
    }

    public static ProblemListFilter parse(String rawStatus,
                                          String rawSeverity,
                                          String rawRuleCode,
                                          String rawInstanceId,
                                          String rawQ,
                                          String rawFrom,
                                          String rawTo,
                                          String rawPage,
                                          String rawSize,
                                          String rawSort) {
        List<FieldViolation> violations = new ArrayList<>();

        ProblemStatus status = parseEnum("status", rawStatus, ProblemStatus.class, violations);
        Severity severity = parseEnum("severity", rawSeverity, Severity.class, violations);
        RuleCode ruleCode = parseEnum("ruleCode", rawRuleCode, RuleCode.class, violations);

        String instanceId = trimToNull(rawInstanceId);
        if (instanceId != null && !INSTANCE_ID_PATTERN.matcher(instanceId).matches()) {
            violations.add(new FieldViolation("instanceId",
                    "must be 2-63 characters of lowercase letters, digits, or hyphens and start with a letter or digit"));
        }

        String q = trimToNull(rawQ);
        if (q != null && q.length() > MAX_Q_LENGTH) {
            violations.add(new FieldViolation("q", "must be at most " + MAX_Q_LENGTH + " characters"));
        }

        Instant from = parseInstant("from", rawFrom, violations);
        Instant to = parseInstant("to", rawTo, violations);
        if (from != null && to != null && from.isAfter(to)) {
            violations.add(new FieldViolation("to", "must not be before from"));
        }

        int page = parsePage(rawPage, violations);
        int size = parseSize(rawSize, violations);
        SortSpec sort = parseSort(rawSort, violations);

        if (!violations.isEmpty()) {
            violations.sort(Comparator.comparing(FieldViolation::field).thenComparing(FieldViolation::message));
            throw new RequestValidationException(violations);
        }
        return new ProblemListFilter(status, severity, ruleCode, instanceId, q, from, to,
                page, size, sort.field(), sort.ascending());
    }

    private static <E extends Enum<E>> E parseEnum(
            String field, String raw, Class<E> type, List<FieldViolation> violations) {
        String value = trimToNull(raw);
        if (value == null) {
            return null;
        }
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException ex) {
            String allowed = Arrays.stream(type.getEnumConstants()).map(Enum::name)
                    .collect(Collectors.joining(", ", "[", "]"));
            violations.add(new FieldViolation(field, "must be one of " + allowed));
            return null;
        }
    }

    private static Instant parseInstant(String field, String raw, List<FieldViolation> violations) {
        String value = trimToNull(raw);
        if (value == null) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException ignored) {
            try {
                return OffsetDateTime.parse(value).toInstant();
            } catch (DateTimeParseException ex) {
                violations.add(new FieldViolation(field,
                        "must be an ISO-8601 instant, e.g. 2026-01-31T12:00:00Z"));
                return null;
            }
        }
    }

    private static int parsePage(String raw, List<FieldViolation> violations) {
        String value = trimToNull(raw);
        if (value == null) {
            return DEFAULT_PAGE;
        }
        try {
            int page = Integer.parseInt(value);
            if (page < 0) {
                violations.add(new FieldViolation("page", "must be zero or greater"));
                return DEFAULT_PAGE;
            }
            return page;
        } catch (NumberFormatException ex) {
            violations.add(new FieldViolation("page", "must be an integer"));
            return DEFAULT_PAGE;
        }
    }

    private static int parseSize(String raw, List<FieldViolation> violations) {
        String value = trimToNull(raw);
        if (value == null) {
            return DEFAULT_SIZE;
        }
        try {
            int size = Integer.parseInt(value);
            if (size < 1 || size > MAX_SIZE) {
                violations.add(new FieldViolation("size", "must be between 1 and " + MAX_SIZE));
                return DEFAULT_SIZE;
            }
            return size;
        } catch (NumberFormatException ex) {
            violations.add(new FieldViolation("size", "must be an integer"));
            return DEFAULT_SIZE;
        }
    }

    private static SortSpec parseSort(String raw, List<FieldViolation> violations) {
        String value = trimToNull(raw);
        if (value == null) {
            return new SortSpec(SortField.LAST_SEEN_AT, false);
        }
        String[] parts = value.split(",", -1);
        if (parts.length > 2) {
            violations.add(new FieldViolation("sort", SORT_MESSAGE));
            return new SortSpec(SortField.LAST_SEEN_AT, false);
        }
        SortField field = SortField.fromApiName(parts[0].trim());
        if (field == null) {
            violations.add(new FieldViolation("sort", SORT_MESSAGE));
        }
        boolean ascending = false;
        if (parts.length == 2) {
            String direction = parts[1].trim().toLowerCase(Locale.ROOT);
            if ("asc".equals(direction)) {
                ascending = true;
            } else if (!"desc".equals(direction)) {
                violations.add(new FieldViolation("sort", "direction must be asc or desc"));
            }
        }
        return new SortSpec(field == null ? SortField.LAST_SEEN_AT : field, ascending);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private record SortSpec(SortField field, boolean ascending) {
    }
}
