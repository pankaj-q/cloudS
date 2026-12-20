package com.instanceguard.ingestion.validation;

import java.util.List;

/** Raised when a request violates the event or instance contract; mapped to HTTP 400. */
public class RequestValidationException extends RuntimeException {

    private final List<FieldViolation> violations;

    public RequestValidationException(List<FieldViolation> violations) {
        super("Request validation failed");
        this.violations = List.copyOf(violations);
    }

    public List<FieldViolation> violations() {
        return violations;
    }
}
