package com.instanceguard.ingestion.messaging;

import com.instanceguard.contracts.messaging.EventMessaging;
import com.instanceguard.ingestion.config.OutboxProperties;
import com.instanceguard.ingestion.domain.OutboxEvent;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Publishes one stored event to RabbitMQ and waits for the broker's publisher confirm.
 *
 * <p>The stored JSON is sent verbatim (no Java serialization, no type headers): the wire contract
 * is the versioned JSON in {@code common-contracts}, nothing else.
 */
@Component
public class OutboxPublisher {

    private final RabbitTemplate rabbitTemplate;
    private final OutboxProperties properties;

    public OutboxPublisher(RabbitTemplate rabbitTemplate, OutboxProperties properties) {
        this.rabbitTemplate = rabbitTemplate;
        this.properties = properties;
    }

    /**
     * @throws PublishFailedException when no confirm arrives in time, the broker nacks, or the
     *                                message is returned as unroutable
     */
    public void publish(OutboxEvent event) {
        MessageProperties messageProperties = new MessageProperties();
        messageProperties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        messageProperties.setContentEncoding(StandardCharsets.UTF_8.name());
        messageProperties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        messageProperties.setMessageId(event.eventId().toString());
        messageProperties.setHeader("x-event-type", event.eventType());
        messageProperties.setHeader("x-schema-version", event.schemaVersion());

        Message message = new Message(event.eventJson().getBytes(StandardCharsets.UTF_8), messageProperties);
        CorrelationData correlation = new CorrelationData(event.eventId().toString());

        rabbitTemplate.send(
                EventMessaging.EVENTS_EXCHANGE,
                EventMessaging.routingKeyFor(event.eventType()),
                message,
                correlation);

        CorrelationData.Confirm confirm;
        try {
            confirm = correlation.getFuture().get(properties.confirmTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PublishFailedException("Interrupted while waiting for publisher confirm", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new PublishFailedException(
                    "No publisher confirm within " + properties.confirmTimeout(), e);
        }

        if (confirm == null || !confirm.isAck()) {
            String reason = confirm == null || confirm.getReason() == null ? "" : ": " + confirm.getReason();
            throw new PublishFailedException("Broker rejected the message (nack)" + reason);
        }
        ReturnedMessage returned = correlation.getReturned();
        if (returned != null) {
            throw new PublishFailedException(
                    "Message was returned as unroutable (" + returned.getReplyCode() + " " + returned.getReplyText() + ")");
        }
    }
}
