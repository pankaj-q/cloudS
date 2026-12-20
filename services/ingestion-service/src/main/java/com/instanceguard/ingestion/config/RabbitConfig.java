package com.instanceguard.ingestion.config;

import com.instanceguard.contracts.messaging.EventMessaging;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Declares the shared event topology so ingestion can publish before the detector has ever
 * started: the queue and its DLX wiring already exist, so messages wait durably. The detector
 * declares the identical topology (idempotent in RabbitMQ).
 */
@Configuration
public class RabbitConfig {

    @Bean
    public Declarables eventTopology() {
        TopicExchange eventsExchange = new TopicExchange(EventMessaging.EVENTS_EXCHANGE, true, false);
        DirectExchange deadLetterExchange = new DirectExchange(EventMessaging.DEAD_LETTER_EXCHANGE, true, false);

        Queue eventsQueue = QueueBuilder.durable(EventMessaging.EVENTS_QUEUE)
                .deadLetterExchange(EventMessaging.DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(EventMessaging.DEAD_LETTER_ROUTING_KEY)
                .build();
        Queue deadLetterQueue = QueueBuilder.durable(EventMessaging.DEAD_LETTER_QUEUE).build();

        return new Declarables(
                eventsExchange,
                deadLetterExchange,
                eventsQueue,
                deadLetterQueue,
                BindingBuilder.bind(eventsQueue).to(eventsExchange).with(EventMessaging.EVENTS_ROUTING_KEY_PATTERN),
                BindingBuilder.bind(deadLetterQueue).to(deadLetterExchange).with(EventMessaging.DEAD_LETTER_ROUTING_KEY));
    }
}
