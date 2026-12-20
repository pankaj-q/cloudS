package com.instanceguard.ingestion.web;

/** Raised when a request body exceeds the configured size limit; mapped to HTTP 413. */
public class PayloadTooLargeException extends RuntimeException {

    public PayloadTooLargeException(String message) {
        super(message);
    }
}
