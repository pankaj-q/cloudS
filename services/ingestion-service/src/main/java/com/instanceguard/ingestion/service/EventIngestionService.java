package com.instanceguard.ingestion.service;

import com.instanceguard.contracts.event.SecurityEvent;
import com.instanceguard.ingestion.domain.EventAcceptance;
import com.instanceguard.ingestion.domain.InstanceNotFoundException;
import com.instanceguard.ingestion.metrics.EventMetrics;
import com.instanceguard.ingestion.persistence.EventRepository;
import com.instanceguard.ingestion.persistence.InstanceRepository;
import com.instanceguard.ingestion.validation.EventValidator;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;

/**
 * Accepts an event: validates the contract and business bounds, checks that the instance is
 * registered, and stores the canonical JSON in the outbox table. Publishing is the
 * {@code OutboxRelay}'s job, so the HTTP response never claims a message was delivered before
 * RabbitMQ confirmed it.
 */
@Service
public class EventIngestionService {

    private final EventValidator eventValidator;
    private final InstanceRepository instanceRepository;
    private final EventRepository eventRepository;
    private final EventMetrics metrics;
    private final JsonMapper jsonMapper;
    private final Clock clock;

    public EventIngestionService(EventValidator eventValidator,
                                 InstanceRepository instanceRepository,
                                 EventRepository eventRepository,
                                 EventMetrics metrics,
                                 JsonMapper jsonMapper,
                                 Clock clock) {
        this.eventValidator = eventValidator;
        this.instanceRepository = instanceRepository;
        this.eventRepository = eventRepository;
        this.metrics = metrics;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
    }

    @Transactional
    @PreAuthorize("hasAnyRole('AGENT', 'ADMIN')")
    public EventAcceptance accept(SecurityEvent event) {
        eventValidator.validate(event);
        if (!instanceRepository.exists(event.instanceId())) {
            throw new InstanceNotFoundException(event.instanceId());
        }

        String eventJson = jsonMapper.writeValueAsString(event);
        boolean inserted = eventRepository.insertIfAbsent(event, eventJson, clock.instant());
        EventAcceptance acceptance = inserted ? EventAcceptance.ACCEPTED : EventAcceptance.DUPLICATE;
        metrics.recordIngested(event.type(), acceptance);
        return acceptance;
    }
}
