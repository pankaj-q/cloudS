package com.instanceguard.ingestion.web;

import com.instanceguard.contracts.event.SecurityEvent;
import com.instanceguard.ingestion.domain.EventAcceptance;
import com.instanceguard.ingestion.service.EventIngestionService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/events")
public class EventController {

    private final EventIngestionService eventIngestionService;

    public EventController(EventIngestionService eventIngestionService) {
        this.eventIngestionService = eventIngestionService;
    }

    /**
     * Accepts one event for asynchronous processing. Always 202 for a well-formed, authorized
     * event: the relay is the only publisher, so a broker outage delays processing instead of
     * failing the request.
     */
    @PostMapping
    public ResponseEntity<EventAcceptedResponse> ingest(@RequestBody SecurityEvent event) {
        EventAcceptance acceptance = eventIngestionService.accept(event);
        return ResponseEntity.accepted().body(new EventAcceptedResponse(event.eventId(), acceptance));
    }
}
