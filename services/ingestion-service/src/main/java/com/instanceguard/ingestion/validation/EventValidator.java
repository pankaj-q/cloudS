package com.instanceguard.ingestion.validation;

import com.instanceguard.contracts.event.EventSchema;
import com.instanceguard.contracts.event.SecurityEvent;
import com.instanceguard.ingestion.config.IngestionProperties;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Validates a deserialized event against the shared contract (Bean Validation on the sealed
 * records) plus source-level rules that annotations cannot express: the schema version must be
 * the one this build understands, and {@code occurredAt} must be within the accepted skew/age.
 */
@Component
public class EventValidator {

    private static final String SCHEMA_VERSION_FIELD = "schemaVersion";
    private static final String OCCURRED_AT_FIELD = "occurredAt";

    private final Validator validator;
    private final IngestionProperties properties;
    private final Clock clock;

    public EventValidator(Validator validator, IngestionProperties properties, Clock clock) {
        this.validator = validator;
        this.properties = properties;
        this.clock = clock;
    }

    public void validate(SecurityEvent event) {
        List<FieldViolation> violations = new ArrayList<>();
        Set<String> violatedBeanFields = new HashSet<>();

        for (ConstraintViolation<SecurityEvent> violation : validator.validate(event)) {
            String field = violation.getPropertyPath().toString();
            violatedBeanFields.add(field);
            violations.add(new FieldViolation(field, violation.getMessage()));
        }

        if (!violatedBeanFields.contains(SCHEMA_VERSION_FIELD)
                && event.schemaVersion() != EventSchema.CURRENT_VERSION) {
            violations.add(new FieldViolation(SCHEMA_VERSION_FIELD,
                    "unsupported schema version " + event.schemaVersion()
                            + "; this service accepts version " + EventSchema.CURRENT_VERSION));
        }

        Instant occurredAt = event.occurredAt();
        if (occurredAt != null && !violatedBeanFields.contains(OCCURRED_AT_FIELD)) {
            Instant now = clock.instant();
            if (occurredAt.isAfter(now.plus(properties.maxFutureSkew()))) {
                violations.add(new FieldViolation(OCCURRED_AT_FIELD,
                        "must not be more than " + properties.maxFutureSkew() + " in the future"));
            } else if (occurredAt.isBefore(now.minus(properties.maxEventAge()))) {
                violations.add(new FieldViolation(OCCURRED_AT_FIELD,
                        "must not be older than " + properties.maxEventAge()));
            }
        }

        if (!violations.isEmpty()) {
            violations.sort(Comparator.comparing(FieldViolation::field).thenComparing(FieldViolation::message));
            throw new RequestValidationException(violations);
        }
    }
}
