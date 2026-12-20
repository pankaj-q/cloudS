package com.instanceguard.ingestion.web;

import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;

/**
 * Single factory for RFC 9457 problem responses so every error (controllers, security filter
 * chain, size filter) shares the same shape: standard members plus {@code code} and
 * {@code traceId} extensions. Callers add {@code errors[]} for validation failures.
 */
@Component
public class ProblemFactory {

    public static final String CODE_UNAUTHORIZED = "UNAUTHORIZED";
    public static final String CODE_FORBIDDEN = "FORBIDDEN";
    public static final String CODE_VALIDATION_FAILED = "VALIDATION_FAILED";
    public static final String CODE_INVALID_EVENT = "INVALID_EVENT";
    public static final String CODE_INSTANCE_NOT_FOUND = "INSTANCE_NOT_FOUND";
    public static final String CODE_PAYLOAD_TOO_LARGE = "PAYLOAD_TOO_LARGE";
    public static final String CODE_METHOD_NOT_ALLOWED = "METHOD_NOT_ALLOWED";
    public static final String CODE_UNSUPPORTED_MEDIA_TYPE = "UNSUPPORTED_MEDIA_TYPE";
    public static final String CODE_NOT_FOUND = "NOT_FOUND";
    public static final String CODE_INTERNAL_ERROR = "INTERNAL_ERROR";

    public ProblemDetail create(HttpStatus status, String code, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        problem.setProperty("code", code);
        String correlationId = MDC.get(CorrelationIdFilter.MDC_KEY);
        if (correlationId != null) {
            problem.setProperty("traceId", correlationId);
        }
        return problem;
    }
}
