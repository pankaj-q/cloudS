package com.instanceguard.detector.messaging;

import com.instanceguard.contracts.event.SecurityEvent;
import com.instanceguard.contracts.messaging.EventMessaging;
import com.instanceguard.detector.metrics.DetectorMetrics;
import com.instanceguard.detector.service.EventProcessor;
import com.instanceguard.detector.service.ProcessResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/**
 * RabbitMQ entry point for {@code detector.events}.
 *
 * <ul>
 *   <li>Decode failures are poison: counted and rejected without requeue so the queue's dead-letter
 *       exchange routes them to {@code detector.events.dlq}.</li>
 *   <li>Valid events run through {@link EventProcessor} inside one transaction. Transient database
 *       failures propagate to the retry advice (bounded attempts, then republish to the DLQ).
 *       Anything else propagates and, because {@code defaultRequeueRejected=false}, is
 *       dead-lettered rather than looping forever.</li>
 *   <li>The container acknowledges the message only after processing (or recovery) succeeds.</li>
 * </ul>
 */
@Component
public class EventMessageListener {

    private static final Logger log = LoggerFactory.getLogger(EventMessageListener.class);

    public static final String MDC_EVENT_ID = "eventId";
    public static final String MDC_INSTANCE_ID = "instanceId";

    private final SecurityEventDecoder decoder;
    private final EventProcessor eventProcessor;
    private final DetectorMetrics metrics;

    public EventMessageListener(SecurityEventDecoder decoder, EventProcessor eventProcessor, DetectorMetrics metrics) {
        this.decoder = decoder;
        this.eventProcessor = eventProcessor;
        this.metrics = metrics;
    }

    @RabbitListener(queues = EventMessaging.EVENTS_QUEUE)
    public void onMessage(Message message) {
        SecurityEvent event;
        try {
            event = decoder.decode(message);
        } catch (PoisonMessageException ex) {
            metrics.recordDlq("invalid_event");
            log.warn("Rejecting poison message to DLQ: {}", ex.getMessage());
            throw new AmqpRejectAndDontRequeueException("Invalid security event message", ex);
        }

        MDC.put(MDC_EVENT_ID, event.eventId().toString());
        MDC.put(MDC_INSTANCE_ID, event.instanceId());
        try {
            ProcessResult result = eventProcessor.process(event);
            metrics.recordProcessed(event.type(), result.duplicate() ? "duplicate" : "ok");
            if (result.duplicate()) {
                log.info("Ignoring duplicate delivery of event {} type={} instance={}",
                        event.eventId(), event.type(), event.instanceId());
            } else {
                log.info("Processed event {} type={} instance={} findings={}",
                        event.eventId(), event.type(), event.instanceId(), result.problemsAffected());
            }
        } catch (RuntimeException ex) {
            metrics.recordProcessed(event.type(), "failed");
            log.warn("Processing event {} type={} instance={} failed: {}",
                    event.eventId(), event.type(), event.instanceId(), ex.getMessage());
            throw ex;
        } finally {
            MDC.remove(MDC_EVENT_ID);
            MDC.remove(MDC_INSTANCE_ID);
        }
    }
}
