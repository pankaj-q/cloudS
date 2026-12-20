package com.instanceguard.detector.messaging;

/** The message body is not a valid, supported {@code SecurityEvent}; route it straight to the DLQ. */
public class PoisonMessageException extends RuntimeException {

    public PoisonMessageException(String message) {
        super(message);
    }

    public PoisonMessageException(String message, Throwable cause) {
        super(message, cause);
    }
}
