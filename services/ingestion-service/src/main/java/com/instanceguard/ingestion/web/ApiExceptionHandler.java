package com.instanceguard.ingestion.web;

import com.instanceguard.ingestion.domain.InstanceNotFoundException;
import com.instanceguard.ingestion.validation.RequestValidationException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.net.URI;

/**
 * Translates every controller-level failure into the single RFC 9457 contract: problem+json with
 * {@code code} and {@code traceId}; validation failures also carry {@code errors[]}. Unexpected
 * exceptions are logged with their stack trace and reported as a generic 500 without internals.
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    private final ProblemFactory problemFactory;

    public ApiExceptionHandler(ProblemFactory problemFactory) {
        this.problemFactory = problemFactory;
    }

    @ExceptionHandler(RequestValidationException.class)
    public ResponseEntity<ProblemDetail> handleRequestValidation(
            RequestValidationException exception, HttpServletRequest request) {
        ProblemDetail problem = problemFactory.create(HttpStatus.BAD_REQUEST,
                ProblemFactory.CODE_VALIDATION_FAILED, "Validation failed",
                "One or more fields in the request are invalid");
        problem.setProperty("errors", exception.violations());
        return respond(HttpStatus.BAD_REQUEST, problem, request);
    }

    @ExceptionHandler(InstanceNotFoundException.class)
    public ResponseEntity<ProblemDetail> handleInstanceNotFound(
            InstanceNotFoundException exception, HttpServletRequest request) {
        ProblemDetail problem = problemFactory.create(HttpStatus.NOT_FOUND,
                ProblemFactory.CODE_INSTANCE_NOT_FOUND, "Instance not found", exception.getMessage());
        return respond(HttpStatus.NOT_FOUND, problem, request);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> handleUnreadableBody(
            HttpMessageNotReadableException exception, HttpServletRequest request) {
        if (hasCause(exception, PayloadTooLargeException.class)) {
            return payloadTooLarge(request);
        }
        boolean isEventRequest = request.getRequestURI().startsWith("/api/v1/events");
        String code = isEventRequest ? ProblemFactory.CODE_INVALID_EVENT : ProblemFactory.CODE_VALIDATION_FAILED;
        String detail = isEventRequest
                ? "Request body is not a valid SecurityEvent; check type, required fields, and JSON syntax"
                : "Request body is missing or is not valid JSON for this endpoint";
        ProblemDetail problem = problemFactory.create(HttpStatus.BAD_REQUEST, code, "Malformed request body", detail);
        return respond(HttpStatus.BAD_REQUEST, problem, request);
    }

    @ExceptionHandler(PayloadTooLargeException.class)
    public ResponseEntity<ProblemDetail> handlePayloadTooLarge(PayloadTooLargeException exception,
                                                               HttpServletRequest request) {
        return payloadTooLarge(request);
    }

    private ResponseEntity<ProblemDetail> payloadTooLarge(HttpServletRequest request) {
        ProblemDetail problem = problemFactory.create(HttpStatus.PAYLOAD_TOO_LARGE,
                ProblemFactory.CODE_PAYLOAD_TOO_LARGE, "Payload too large",
                "The request body exceeds the maximum allowed size");
        return respond(HttpStatus.PAYLOAD_TOO_LARGE, problem, request);
    }

    @ExceptionHandler({
            MethodArgumentNotValidException.class,
            HandlerMethodValidationException.class,
            ConstraintViolationException.class,
            MissingServletRequestParameterException.class,
            MissingRequestHeaderException.class,
            MethodArgumentTypeMismatchException.class
    })
    public ResponseEntity<ProblemDetail> handleBindingFailure(Exception exception, HttpServletRequest request) {
        ProblemDetail problem = problemFactory.create(HttpStatus.BAD_REQUEST,
                ProblemFactory.CODE_VALIDATION_FAILED, "Validation failed",
                "One or more request parameters are invalid or missing");
        return respond(HttpStatus.BAD_REQUEST, problem, request);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ProblemDetail> handleMethodNotSupported(
            HttpRequestMethodNotSupportedException exception, HttpServletRequest request) {
        ProblemDetail problem = problemFactory.create(HttpStatus.METHOD_NOT_ALLOWED,
                ProblemFactory.CODE_METHOD_NOT_ALLOWED, "Method not allowed",
                "HTTP " + exception.getMethod() + " is not supported for this path");
        return respond(HttpStatus.METHOD_NOT_ALLOWED, problem, request);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ProblemDetail> handleUnsupportedMediaType(
            HttpMediaTypeNotSupportedException exception, HttpServletRequest request) {
        ProblemDetail problem = problemFactory.create(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                ProblemFactory.CODE_UNSUPPORTED_MEDIA_TYPE, "Unsupported media type",
                "Content-Type must be application/json");
        return respond(HttpStatus.UNSUPPORTED_MEDIA_TYPE, problem, request);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ProblemDetail> handleNoResource(NoResourceFoundException exception,
                                                          HttpServletRequest request) {
        ProblemDetail problem = problemFactory.create(HttpStatus.NOT_FOUND,
                ProblemFactory.CODE_NOT_FOUND, "Not found", "No endpoint exists for this path");
        return respond(HttpStatus.NOT_FOUND, problem, request);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(Exception exception, HttpServletRequest request) {
        log.error("Unhandled exception while processing {} {}", request.getMethod(), request.getRequestURI(),
                exception);
        ProblemDetail problem = problemFactory.create(HttpStatus.INTERNAL_SERVER_ERROR,
                ProblemFactory.CODE_INTERNAL_ERROR, "Internal server error",
                "An unexpected error occurred; quote the traceId when reporting it");
        return respond(HttpStatus.INTERNAL_SERVER_ERROR, problem, request);
    }

    private static ResponseEntity<ProblemDetail> respond(
            HttpStatus status, ProblemDetail problem, HttpServletRequest request) {
        problem.setInstance(URI.create(request.getRequestURI()));
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }

    private static boolean hasCause(Throwable throwable, Class<? extends Throwable> type) {
        Throwable current = throwable;
        int depth = 0;
        while (current != null && depth++ < 16) {
            if (type.isInstance(current)) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
