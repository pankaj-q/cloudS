package com.instanceguard.ingestion.validation;

/** One field error in an RFC 9457 validation response. */
public record FieldViolation(String field, String message) {
}
