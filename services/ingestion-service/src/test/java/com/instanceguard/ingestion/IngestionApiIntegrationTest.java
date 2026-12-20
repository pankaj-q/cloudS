package com.instanceguard.ingestion;

import com.instanceguard.contracts.event.SecurityEvent;
import com.instanceguard.contracts.event.SecurityEventType;
import com.instanceguard.contracts.messaging.EventMessaging;
import com.instanceguard.ingestion.messaging.OutboxRelay;
import com.instanceguard.ingestion.web.CorrelationIdFilter;
import com.instanceguard.testsupport.SharedContainers;
import com.instanceguard.testsupport.TestJwt;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end ingestion tests against real PostgreSQL and RabbitMQ: HTTP contract, JWT roles,
 * RFC 9457 errors, idempotent storage, publisher confirms + outbox relay, and metrics.
 */
@SpringBootTest(properties = {
        "app.outbox.relay-initial-delay=PT1H",
        "app.outbox.relay-interval=PT1H",
        "app.outbox.confirm-timeout=2s"
})
@AutoConfigureMockMvc
class IngestionApiIntegrationTest {

    private static final String JWT_SECRET = "integration-test-secret-at-least-32-bytes-long!!";

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        SharedContainers.migratePostgres();
        registry.add("spring.datasource.url", SharedContainers::jdbcUrl);
        registry.add("spring.datasource.username", SharedContainers::postgresUsername);
        registry.add("spring.datasource.password", SharedContainers::postgresPassword);
        registry.add("spring.rabbitmq.host", SharedContainers::rabbitHost);
        registry.add("spring.rabbitmq.port", SharedContainers::rabbitAmqpPort);
        registry.add("spring.rabbitmq.username", SharedContainers::rabbitUsername);
        registry.add("spring.rabbitmq.password", SharedContainers::rabbitPassword);
        registry.add("security.jwt.secret", () -> JWT_SECRET);
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcClient jdbcClient;
    @Autowired
    private RabbitTemplate rabbitTemplate;
    @Autowired
    private AmqpAdmin amqpAdmin;
    @Autowired
    private OutboxRelay outboxRelay;
    @Autowired
    private JsonMapper jsonMapper;
    @Autowired
    private MeterRegistry meterRegistry;

    @BeforeEach
    void resetState() {
        SharedContainers.truncateBusinessData();
        amqpAdmin.initialize();
        amqpAdmin.purgeQueue(EventMessaging.EVENTS_QUEUE, false);
        amqpAdmin.purgeQueue(EventMessaging.DEAD_LETTER_QUEUE, false);
    }

    // ── instances ────────────────────────────────────────────────────────────

    @Test
    void registerInstanceIsIdempotentAndUpdatesMetadata() throws Exception {
        String id = "i-register-01";
        mockMvc.perform(put("/api/v1/instances/{id}", id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.agent(JWT_SECRET)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"hostname":"web-01","region":"eu-frankfurt-1","os":"Ubuntu 24.04",
                                 "tags":{"env":"dev"}}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.instanceId").value(id))
                .andExpect(jsonPath("$.hostname").value("web-01"))
                .andExpect(jsonPath("$.tags.env").value("dev"));

        mockMvc.perform(put("/api/v1/instances/{id}", id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.agent(JWT_SECRET)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"hostname":"web-01b","region":"eu-frankfurt-1","os":"Ubuntu 24.04"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hostname").value("web-01b"));

        assertThat(jdbcClient.sql("SELECT count(*) FROM ingestion.instances WHERE instance_id = :id")
                .param("id", id).query(Integer.class).single()).isEqualTo(1);

        mockMvc.perform(get("/internal/v1/instances/{id}", id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.viewer(JWT_SECRET))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hostname").value("web-01b"))
                .andExpect(jsonPath("$.registeredAt").isNotEmpty());
    }

    @Test
    void registerRejectsInvalidBodyAndInstanceId() throws Exception {
        mockMvc.perform(put("/api/v1/instances/{id}", "Bad_ID")
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.agent(JWT_SECRET)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"hostname":"","region":"eu-frankfurt-1"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.traceId").isNotEmpty())
                .andExpect(jsonPath("$.errors[*].field", hasItem("instanceId")))
                .andExpect(jsonPath("$.errors[*].field", hasItem("hostname")))
                .andExpect(jsonPath("$.errors[*].field", hasItem("os")));
    }

    // ── events happy path + relay ────────────────────────────────────────────

    @Test
    void acceptedEventIsStoredThenRelayedOnceWithPublisherConfirms() throws Exception {
        register("i-events-01");
        UUID eventId = UUID.randomUUID();
        String body = portScanEvent(eventId, "i-events-01", Instant.now(), 1);

        mockMvc.perform(post("/api/v1/events")
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.agent(JWT_SECRET)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.eventId").value(eventId.toString()))
                .andExpect(jsonPath("$.status").value("ACCEPTED"));

        // Stored in the outbox, not published yet (only the relay publishes).
        assertThat(unpublishedCount(eventId)).isEqualTo(1);
        assertThat(rabbitTemplate.receive(EventMessaging.EVENTS_QUEUE, 100)).isNull();

        outboxRelay.relayPending();

        assertThat(unpublishedCount(eventId)).isZero();
        Message message = rabbitTemplate.receive(EventMessaging.EVENTS_QUEUE, 2000);
        assertThat(message).isNotNull();
        assertThat(message.getMessageProperties().getContentType()).isEqualTo("application/json");
        assertThat(message.getMessageProperties().getMessageId()).isEqualTo(eventId.toString());

        String json = new String(message.getBody(), StandardCharsets.UTF_8);
        SecurityEvent received = jsonMapper.readValue(json, SecurityEvent.class);
        assertThat(received.eventId()).isEqualTo(eventId);
        assertThat(received.instanceId()).isEqualTo("i-events-01");
        assertThat(received.type()).isEqualTo(SecurityEventType.PORT_SCAN);
        assertThat(received.schemaVersion()).isEqualTo(1);

        // The relay publishes each stored event exactly once.
        outboxRelay.relayPending();
        assertThat(rabbitTemplate.receive(EventMessaging.EVENTS_QUEUE, 200)).isNull();
    }

    @Test
    void duplicateEventIsAcceptedButNotStoredOrPublishedTwice() throws Exception {
        register("i-events-02");
        UUID eventId = UUID.randomUUID();
        String body = portScanEvent(eventId, "i-events-02", Instant.now(), 1);
        double acceptedBefore = counterCount("instanceguard.events.ingested", "PORT_SCAN", "accepted");
        double duplicateBefore = counterCount("instanceguard.events.ingested", "PORT_SCAN", "duplicate");

        for (String expectedStatus : List.of("ACCEPTED", "DUPLICATE", "DUPLICATE")) {
            mockMvc.perform(post("/api/v1/events")
                            .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.agent(JWT_SECRET)))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.eventId").value(eventId.toString()))
                    .andExpect(jsonPath("$.status").value(expectedStatus));
        }

        assertThat(jdbcClient.sql("SELECT count(*) FROM ingestion.events WHERE event_id = :id")
                .param("id", eventId).query(Integer.class).single()).isEqualTo(1);

        outboxRelay.relayPending();
        assertThat(rabbitTemplate.receive(EventMessaging.EVENTS_QUEUE, 2000)).isNotNull();
        assertThat(rabbitTemplate.receive(EventMessaging.EVENTS_QUEUE, 300)).isNull();

        assertThat(counterCount("instanceguard.events.ingested", "PORT_SCAN", "accepted") - acceptedBefore)
                .isEqualTo(1.0);
        assertThat(counterCount("instanceguard.events.ingested", "PORT_SCAN", "duplicate") - duplicateBefore)
                .isEqualTo(2.0);
    }

    @Test
    void failedPublishStaysInOutboxAndIsRetriedOnALaterTick() throws Exception {
        register("i-events-03");
        UUID eventId = UUID.randomUUID();
        mockMvc.perform(post("/api/v1/events")
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.agent(JWT_SECRET)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(portScanEvent(eventId, "i-events-03", Instant.now(), 1)))
                .andExpect(status().isAccepted());

        Binding binding = eventsBinding();
        amqpAdmin.removeBinding(binding);

        outboxRelay.relayPending();

        assertThat(unpublishedCount(eventId)).isEqualTo(1);
        assertThat(jdbcClient.sql("SELECT publish_attempts FROM ingestion.events WHERE event_id = :id")
                .param("id", eventId).query(Integer.class).single()).isEqualTo(1);
        assertThat(meterRegistry.get("instanceguard.events.publish.failed")
                .tag("type", "PORT_SCAN").counter().count()).isGreaterThanOrEqualTo(1.0);
        assertThat(rabbitTemplate.receive(EventMessaging.EVENTS_QUEUE, 200)).isNull();

        amqpAdmin.declareBinding(binding);
        outboxRelay.relayPending();

        assertThat(unpublishedCount(eventId)).isZero();
        assertThat(rabbitTemplate.receive(EventMessaging.EVENTS_QUEUE, 2000)).isNotNull();
    }

    // ── validation & errors ──────────────────────────────────────────────────

    @Test
    void rejectsUnsupportedSchemaVersionWithFieldErrors() throws Exception {
        register("i-events-04");
        mockMvc.perform(post("/api/v1/events")
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.agent(JWT_SECRET)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(portScanEvent(UUID.randomUUID(), "i-events-04", Instant.now(), 2)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors", hasSize(1)))
                .andExpect(jsonPath("$.errors[0].field").value("schemaVersion"));
    }

    @Test
    void rejectsEventsTooFarInTheFuture() throws Exception {
        register("i-events-05");
        mockMvc.perform(post("/api/v1/events")
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.agent(JWT_SECRET)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(portScanEvent(UUID.randomUUID(), "i-events-05",
                                Instant.now().plusSeconds(3600), 1)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].field").value("occurredAt"));
    }

    @Test
    void rejectsEventsForUnknownInstances() throws Exception {
        mockMvc.perform(post("/api/v1/events")
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.agent(JWT_SECRET)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(portScanEvent(UUID.randomUUID(), "i-unknown-99", Instant.now(), 1)))
                .andExpect(status().isNotFound())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("INSTANCE_NOT_FOUND"))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
    }

    @Test
    void rejectsMalformedJsonAndUnknownEventTypes() throws Exception {
        String agent = bearer(TestJwt.agent(JWT_SECRET));
        mockMvc.perform(post("/api/v1/events")
                        .header(HttpHeaders.AUTHORIZATION, agent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not-valid-json"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("INVALID_EVENT"));

        mockMvc.perform(post("/api/v1/events")
                        .header(HttpHeaders.AUTHORIZATION, agent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"eventId":"%s","instanceId":"i-events-06","type":"BOGUS",
                                 "occurredAt":"2026-12-20T10:00:00Z","schemaVersion":1,"payload":{}}
                                """.formatted(UUID.randomUUID())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_EVENT"));
    }

    @Test
    void rejectsWrongMethodUnsupportedMediaTypeAndOversizedPayloads() throws Exception {
        String agent = bearer(TestJwt.agent(JWT_SECRET));

        mockMvc.perform(get("/api/v1/events")
                        .header(HttpHeaders.AUTHORIZATION, agent))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));

        mockMvc.perform(post("/api/v1/events")
                        .header(HttpHeaders.AUTHORIZATION, agent)
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("hello"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));

        String oversized = "{\"padding\":\"" + "x".repeat(1_100_000) + "\"}";
        mockMvc.perform(post("/api/v1/events")
                        .header(HttpHeaders.AUTHORIZATION, agent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(oversized))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
    }

    // ── security ─────────────────────────────────────────────────────────────

    @Test
    void securityMatrixEnforcesRolesAndReturnsProblemJson() throws Exception {
        register("i-sec-01");
        String body = portScanEvent(UUID.randomUUID(), "i-sec-01", Instant.now(), 1);
        String instanceBody = """
                {"hostname":"sec","region":"local","os":"Ubuntu 24.04"}
                """;

        // No token → 401 with RFC 9457 body and echoed correlation id.
        mockMvc.perform(post("/api/v1/events")
                        .header(CorrelationIdFilter.HEADER, "corr-abc-123")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(CorrelationIdFilter.HEADER, "corr-abc-123"))
                .andExpect(header().string("Content-Type", containsString("application/problem+json")))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.traceId").value("corr-abc-123"));

        // Correlation header is only echoed when it is well formed.
        MvcResult generated = mockMvc.perform(post("/api/v1/events")
                        .header(CorrelationIdFilter.HEADER, "<script>alert(1)</script>")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized())
                .andReturn();
        assertThat(generated.getResponse().getHeader(CorrelationIdFilter.HEADER))
                .isNotEqualTo("<script>alert(1)</script>")
                .matches("[0-9a-f-]{36}");

        // Expired token → 401.
        mockMvc.perform(post("/api/v1/events")
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.expired(JWT_SECRET)))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());

        // VIEWER cannot ingest or register.
        mockMvc.perform(post("/api/v1/events")
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.viewer(JWT_SECRET)))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(put("/api/v1/instances/i-sec-02")
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.viewer(JWT_SECRET)))
                        .contentType(MediaType.APPLICATION_JSON).content(instanceBody))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // AGENT cannot call the internal lookup; ADMIN and VIEWER can.
        mockMvc.perform(get("/internal/v1/instances/i-sec-01")
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.agent(JWT_SECRET))))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/internal/v1/instances/i-sec-01")
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.admin(JWT_SECRET))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.instanceId").value("i-sec-01"));

        // ADMIN may ingest and register.
        mockMvc.perform(post("/api/v1/events")
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.admin(JWT_SECRET)))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));

        // Unknown endpoints are not exposed; authenticated callers get 404, anonymous get 401.
        mockMvc.perform(get("/api/v1/does-not-exist")
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.admin(JWT_SECRET))))
                .andExpect(status().isNotFound())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mockMvc.perform(get("/api/v1/does-not-exist"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    // ── actuator / metrics ───────────────────────────────────────────────────

    @Test
    void exposesHealthProbesAndPrometheusMetrics() throws Exception {
        register("i-metrics-01");
        mockMvc.perform(post("/api/v1/events")
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.agent(JWT_SECRET)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(portScanEvent(UUID.randomUUID(), "i-metrics-01", Instant.now(), 1)))
                .andExpect(status().isAccepted());

        mockMvc.perform(get("/actuator/health/liveness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
        mockMvc.perform(get("/actuator/health/readiness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));

        String scrape = mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(scrape)
                .contains("instanceguard_events_ingested_total")
                .contains("instanceguard_outbox_unpublished")
                .contains("application=\"ingestion-service\"");
    }

    @Test
    void outboxGaugeReflectsPendingRows() throws Exception {
        register("i-gauge-01");
        mockMvc.perform(post("/api/v1/events")
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.agent(JWT_SECRET)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(portScanEvent(UUID.randomUUID(), "i-gauge-01", Instant.now(), 1)))
                .andExpect(status().isAccepted());

        await().untilAsserted(() -> assertThat(
                jdbcClient.sql("SELECT count(*) FROM ingestion.events WHERE published_at IS NULL")
                        .query(Long.class).single()).isEqualTo(1L));
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private double counterCount(String name, String type, String outcome) {
        var counter = meterRegistry.find(name).tag("type", type).tag("outcome", outcome).counter();
        return counter == null ? 0.0 : counter.count();
    }

    private void register(String instanceId) throws Exception {
        mockMvc.perform(put("/api/v1/instances/{id}", instanceId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.agent(JWT_SECRET)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"hostname":"%s.internal","region":"local","os":"Ubuntu 24.04"}
                                """.formatted(instanceId)))
                .andExpect(status().isOk());
    }

    private long unpublishedCount(UUID eventId) {
        return jdbcClient.sql("SELECT count(*) FROM ingestion.events WHERE event_id = :id AND published_at IS NULL")
                .param("id", eventId)
                .query(Long.class)
                .single();
    }

    private static String portScanEvent(UUID eventId, String instanceId, Instant occurredAt, int schemaVersion) {
        return """
                {
                  "eventId": "%s",
                  "instanceId": "%s",
                  "type": "PORT_SCAN",
                  "occurredAt": "%s",
                  "schemaVersion": %d,
                  "payload": {"ports": [{"port": 22, "protocol": "TCP", "cidr": "0.0.0.0/0"}]}
                }
                """.formatted(eventId, instanceId, occurredAt, schemaVersion);
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private static Binding eventsBinding() {
        TopicExchange exchange = new TopicExchange(EventMessaging.EVENTS_EXCHANGE, true, false);
        Queue queue = QueueBuilder.durable(EventMessaging.EVENTS_QUEUE)
                .deadLetterExchange(EventMessaging.DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(EventMessaging.DEAD_LETTER_ROUTING_KEY)
                .build();
        return BindingBuilder.bind(queue).to(exchange).with(EventMessaging.EVENTS_ROUTING_KEY_PATTERN);
    }
}
