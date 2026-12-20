package com.instanceguard.ingestion.messaging;

/** A publish to RabbitMQ did not receive a positive publisher confirm. */
public class PublishFailedException extends RuntimeException {

    public PublishFailedException(String message) {
        super(message);
    }

    public PublishFailedException(String message, Throwable cause) {
        super(message, cause);
    }
}
