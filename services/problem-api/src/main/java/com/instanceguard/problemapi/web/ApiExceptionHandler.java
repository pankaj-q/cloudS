package com.instanceguard.problemapi.web;

import com.instanceguard.problemapi.auth.InvalidCredentialsException;
import com.instanceguard.problemapi.problem.InvalidTransitionException;
import com.instanceguard.problemapi.problem.PreconditionFailedException;
import com.instanceguard.problemapi.problem.PreconditionRequiredException;
import com.instanceguard.problemapi.problem.ProblemNotFoundException;
import com.instanceguard.problemapi.validation.FieldViolation;
import com.instanceguard.problemapi.validation.RequestValidationException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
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
import tools.jackson.core.JacksonException;
import tools.jackson.databind.exc.MismatchedInputException;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Translates controller-level failures into the single RFC 9457 contract: {@code problem+json}
 * with {@code code} and {@code traceId}; validation failures also carry {@code errors[]}.
 * Unexpected exceptions are logged with their stack trace and returned as a generic 500.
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

    @ExceptionHandler(InvalidCredentialsException.class)
    public ResponseEntity<ProblemDetail> handleInvalidCredentials(
            InvalidCredentialsException exception, HttpServletRequest request) {
        ProblemDetail problem = problemFactory.create(HttpStatus.UNAUTHORIZED,
                ProblemFactory.CODE_INVALID_CREDENTIALS, "Invalid credentials",
                "Invalid username or password");
        return respond(HttpStatus.UNAUTHORIZED, problem, request);
    }

    @ExceptionHandler(ProblemNotFoundException.class)
    public ResponseEntity<ProblemDetail> handleProblemNotFound(
            ProblemNotFoundException exception, HttpServletRequest request) {
        ProblemDetail problem = problemFactory.create(HttpStatus.NOT_FOUND,
                ProblemFactory.CODE_PROBLEM_NOT_FOUND, "Problem not found", exception.getMessage());
        return respond(HttpStatus.NOT_FOUND, problem, request);
    }

    @ExceptionHandler(InvalidTransitionException.class)
    public ResponseEntity<ProblemDetail> handleInvalidTransition(
            InvalidTransitionException exception, HttpServletRequest request) {
        ProblemDetail problem = problemFactory.create(HttpStatus.CONFLICT,
                ProblemFactory.CODE_INVALID_TRANSITION, "Invalid transition", exception.getMessage());
        return respond(HttpStatus.CONFLICT, problem, request);
    }

    @ExceptionHandler(PreconditionFailedException.class)
    public ResponseEntity<ProblemDetail> handlePreconditionFailed(
            PreconditionFailedException exception, HttpServletRequest request) {
        ProblemDetail problem = problemFactory.create(HttpStatus.PRECONDITION_FAILED,
                ProblemFactory.CODE_PRECONDITION_FAILED, "Precondition failed", exception.getMessage());
        problem.setProperty("currentVersion", exception.currentVersion());
        return respond(HttpStatus.PRECONDITION_FAILED, problem, request);
    }

    @ExceptionHandler(PreconditionRequiredException.class)
    public ResponseEntity<ProblemDetail> handlePreconditionRequired(
            PreconditionRequiredException exception, HttpServletRequest request) {
        ProblemDetail problem = problemFactory.create(HttpStatus.PRECONDITION_REQUIRED,
                ProblemFactory.CODE_PRECONDITION_REQUIRED, "Precondition required", exception.getMessage());
        return respond(HttpStatus.PRECONDITION_REQUIRED, problem, request);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ProblemDetail> handleAccessDenied(
            AccessDeniedException exception, HttpServletRequest request) {
        ProblemDetail problem = problemFactory.create(HttpStatus.FORBIDDEN,
                ProblemFactory.CODE_FORBIDDEN, "Forbidden",
                "The authenticated identity is not allowed to perform this action");
        return respond(HttpStatus.FORBIDDEN, problem, request);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> handleBodyValidation(
            MethodArgumentNotValidException exception, HttpServletRequest request) {
        List<FieldViolation> violations = new ArrayList<>();
        for (FieldError error : exception.getBindingResult().getFieldErrors()) {
            violations.add(new FieldViolation(error.getField(), messageOrFallback(error.getDefaultMessage())));
        }
        for (ObjectError error : exception.getBindingResult().getGlobalErrors()) {
            violations.add(new FieldViolation(error.getObjectName(), messageOrFallback(error.getDefaultMessage())));
        }
        return validationFailed(violations, request);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ProblemDetail> handleConstraintViolation(
            ConstraintViolationException exception, HttpServletRequest request) {
        List<FieldViolation> violations = new ArrayList<>();
        for (ConstraintViolation<?> violation : exception.getConstraintViolations()) {
            violations.add(new FieldViolation(violation.getPropertyPath().toString(),
                    messageOrFallback(violation.getMessage())));
        }
        return validationFailed(violations, request);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ProblemDetail> handleTypeMismatch(
            MethodArgumentTypeMismatchException exception, HttpServletRequest request) {
        String field = exception.getName() == null ? "request" : exception.getName();
        String expected = exception.getRequiredType() == null
                ? "the expected type"
                : exception.getRequiredType().getSimpleName();
        return validationFailed(
                List.of(new FieldViolation(field, "must be a valid " + expected)), request);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> handleUnreadableBody(
            HttpMessageNotReadableException exception, HttpServletRequest request) {
        List<FieldViolation> violations = extractJsonViolations(exception);
        ProblemDetail problem = problemFactory.create(HttpStatus.BAD_REQUEST,
                ProblemFactory.CODE_VALIDATION_FAILED, "Malformed request body",
                violations.isEmpty()
                        ? "Request body is missing or is not valid JSON for this endpoint"
                        : "One or more fields in the request are invalid");
        if (!violations.isEmpty()) {
            problem.setProperty("errors", sorted(violations));
        }
        return respond(HttpStatus.BAD_REQUEST, problem, request);
    }

    @ExceptionHandler({
            HandlerMethodValidationException.class,
            MissingServletRequestParameterException.class,
            MissingRequestHeaderException.class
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
    public ResponseEntity<ProblemDetail> handleNoResource(
            NoResourceFoundException exception, HttpServletRequest request) {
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

    private ResponseEntity<ProblemDetail> validationFailed(
            List<FieldViolation> violations, HttpServletRequest request) {
        ProblemDetail problem = problemFactory.create(HttpStatus.BAD_REQUEST,
                ProblemFactory.CODE_VALIDATION_FAILED, "Validation failed",
                "One or more fields in the request are invalid");
        problem.setProperty("errors", sorted(violations));
        return respond(HttpStatus.BAD_REQUEST, problem, request);
    }

    private static List<FieldViolation> extractJsonViolations(HttpMessageNotReadableException exception) {
        Throwable current = exception.getMostSpecificCause();
        for (int depth = 0; current != null && depth < 16; depth++) {
            if (current instanceof JacksonException jackson) {
                List<JacksonException.Reference> path = jackson.getPath();
                String field = path == null
                        ? ""
                        : path.stream()
                                .map(JacksonException.Reference::getPropertyName)
                                .filter(Objects::nonNull)
                                .collect(Collectors.joining("."));
                if (field.isEmpty()) {
                    return List.of();
                }
                return List.of(new FieldViolation(field, invalidValueMessage(current)));
            }
            current = current.getCause();
        }
        return List.of();
    }

    private static String invalidValueMessage(Throwable cause) {
        if (cause instanceof MismatchedInputException mismatch
                && mismatch.getTargetType() != null
                && mismatch.getTargetType().isEnum()) {
            String allowed = Arrays.stream(mismatch.getTargetType().getEnumConstants())
                    .map(String::valueOf)
                    .collect(Collectors.joining(", ", "[", "]"));
            return "must be one of " + allowed;
        }
        return "has an invalid value";
    }

    private static List<FieldViolation> sorted(List<FieldViolation> violations) {
        List<FieldViolation> copy = new ArrayList<>(violations);
        copy.sort(Comparator.comparing(FieldViolation::field).thenComparing(FieldViolation::message));
        return copy;
    }

    private static String messageOrFallback(String message) {
        return message == null || message.isBlank() ? "is invalid" : message;
    }

    private static ResponseEntity<ProblemDetail> respond(
            HttpStatus status, ProblemDetail problem, HttpServletRequest request) {
        problem.setInstance(URI.create(request.getRequestURI()));
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }
}
