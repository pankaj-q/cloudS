package com.instanceguard.detector.messaging;

import com.instanceguard.contracts.event.EventSchema;
import com.instanceguard.contracts.event.SecurityEvent;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.springframework.amqp.core.Message;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

/**
 * Decodes a raw RabbitMQ message into the sealed {@link SecurityEvent} contract. No Java type
 * headers are trusted or required: the JSON {@code type} discriminator selects the subtype.
 * Anything that does not satisfy the contract (bad JSON, unknown type, missing fields, invalid
 * payload bounds, unsupported schema version) is a poison message.
 */
@Component
public class SecurityEventDecoder {

    private final JsonMapper jsonMapper;
    private final Validator validator;

    public SecurityEventDecoder(JsonMapper jsonMapper, Validator validator) {
        this.jsonMapper = jsonMapper;
        this.validator = validator;
    }

    public SecurityEvent decode(Message message) {
        byte[] body = message.getBody();
        if (body == null || body.length == 0) {
            throw new PoisonMessageException("message body is empty");
        }

        SecurityEvent event;
        try {
            event = jsonMapper.readValue(body, SecurityEvent.class);
        } catch (RuntimeException ex) {
            throw new PoisonMessageException("message is not a valid SecurityEvent JSON document", ex);
        }
        if (event == null) {
            throw new PoisonMessageException("message body is JSON null");
        }

        List<String> violations = validator.validate(event).stream()
                .map(SecurityEventDecoder::describe)
                .sorted()
                .toList();
        if (!violations.isEmpty()) {
            throw new PoisonMessageException("event failed contract validation: " + String.join("; ", violations));
        }
        if (event.schemaVersion() != EventSchema.CURRENT_VERSION) {
            throw new PoisonMessageException("unsupported schema version " + event.schemaVersion());
        }
        return event;
    }

    private static String describe(ConstraintViolation<SecurityEvent> violation) {
        return violation.getPropertyPath() + " " + violation.getMessage();
    }
}
