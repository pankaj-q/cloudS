package com.instanceguard.detector;

import com.instanceguard.contracts.event.AuthLogEvent;
import com.instanceguard.contracts.event.AuthLogPayload;
import com.instanceguard.contracts.event.AuthService;
import com.instanceguard.contracts.event.ConfigSnapshotEvent;
import com.instanceguard.contracts.event.ConfigSnapshotPayload;
import com.instanceguard.contracts.event.EventSchema;
import com.instanceguard.contracts.event.InstalledPackage;
import com.instanceguard.contracts.event.PackageInventoryEvent;
import com.instanceguard.contracts.event.PackageInventoryPayload;
import com.instanceguard.contracts.event.PortExposure;
import com.instanceguard.contracts.event.PortScanEvent;
import com.instanceguard.contracts.event.PortScanPayload;
import com.instanceguard.contracts.event.SecurityEvent;
import com.instanceguard.contracts.event.SecurityEventType;
import com.instanceguard.contracts.event.TransportProtocol;
import com.instanceguard.contracts.messaging.EventMessaging;
import com.instanceguard.contracts.problem.RuleCode;
import com.instanceguard.contracts.problem.Severity;
import com.instanceguard.detector.rules.RuleCatalogue;
import com.instanceguard.detector.service.EventProcessor;
import com.instanceguard.testsupport.SharedContainers;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.retry.RepublishMessageRecoverer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end detector tests against real PostgreSQL and RabbitMQ: message consumption, rule
 * outcomes, idempotency, transactional upserts, recurrence after closure, DLQ routing for poison
 * and retry-exhausted messages, rule configuration, and observability endpoints.
 */
@SpringBootTest(properties = {
        "spring.rabbitmq.listener.simple.concurrency=1",
        "spring.rabbitmq.listener.simple.max-concurrency=1",
        "app.detector.rules-refresh-interval=PT1H",
        "app.detector.window-eviction-initial-delay=PT1H",
        "app.detector.window-eviction-interval=PT1H"
})
@AutoConfigureMockMvc
class DetectorIntegrationTest {

    private static final Instant T0 = Instant.parse("2026-12-20T08:00:00Z");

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
    }

    @Autowired
    private JdbcClient jdbcClient;
    @Autowired
    private RabbitTemplate rabbitTemplate;
    @Autowired
    private AmqpAdmin amqpAdmin;
    @Autowired
    private JsonMapper jsonMapper;
    @Autowired
    private MeterRegistry meterRegistry;
    @Autowired
    private RuleCatalogue ruleCatalogue;
    @Autowired
    private MockMvc mockMvc;

    @MockitoSpyBean
    private EventProcessor eventProcessor;

    @BeforeEach
    void resetState() {
        Mockito.reset(eventProcessor);
        SharedContainers.truncateBusinessData();
        amqpAdmin.initialize();
        amqpAdmin.purgeQueue(EventMessaging.EVENTS_QUEUE, false);
        amqpAdmin.purgeQueue(EventMessaging.DEAD_LETTER_QUEUE, false);
    }

    @AfterEach
    void clearStubs() {
        Mockito.reset(eventProcessor);
    }

    // ── detection happy paths ───────────────────────────────────────────────

    @Test
    void portScanCreatesOpenProblemsForWorldOpenSshAndSensitivePorts() {
        String instance = "i-scan-01";
        PortScanEvent event = new PortScanEvent(UUID.randomUUID(), instance, SecurityEventType.PORT_SCAN, T0,
                EventSchema.CURRENT_VERSION, new PortScanPayload(List.of(
                new PortExposure(22, TransportProtocol.TCP, "0.0.0.0/0"),
                new PortExposure(3389, TransportProtocol.TCP, "0.0.0.0/0"),
                new PortExposure(3389, TransportProtocol.TCP, "::/0"),
                new PortExposure(5432, TransportProtocol.TCP, "10.0.0.0/8"),
                new PortExposure(80, TransportProtocol.TCP, "0.0.0.0/0"))));

        publish(event);
        awaitProcessed(event.eventId());

        assertThat(processedRow(event.eventId()).problemsAffected()).isEqualTo(2);
        List<ProblemRow> problems = allProblems(instance);
        assertThat(problems).extracting(ProblemRow::ruleCode)
                .containsExactly("SENSITIVE_PORT_EXPOSED", "SSH_OPEN_TO_WORLD");

        ProblemRow sensitive = problems.get(0);
        assertThat(sensitive.dedupeKey()).isEqualTo("port:3389");
        assertThat(sensitive.severity()).isEqualTo("HIGH");
        assertThat(sensitive.status()).isEqualTo("OPEN");
        assertThat(sensitive.closedAt()).isNull();
        assertThat(sensitive.occurrenceCount()).isEqualTo(1);
        assertThat(sensitive.dedupeKey()).doesNotContain("5432");
        assertThat(sensitive.evidence())
                .containsEntry("port", 3389)
                .containsEntry("protocol", "TCP")
                .containsEntry("cidr", "0.0.0.0/0")
                .containsEntry("eventId", event.eventId().toString());

        ProblemRow ssh = problems.get(1);
        assertThat(ssh.dedupeKey()).isEqualTo("port:22");
        assertThat(ssh.severity()).isEqualTo("CRITICAL");
        assertThat(ssh.status()).isEqualTo("OPEN");
        assertThat(ssh.firstSeenAt()).isEqualTo(T0);
        assertThat(ssh.lastSeenAt()).isEqualTo(T0);
        assertThat(ssh.evidence()).containsEntry("port", 22).containsEntry("cidr", "0.0.0.0/0");
    }

    @Test
    void duplicateDeliveryIsProcessedOnceAndCountsAsDuplicate() {
        String instance = "i-duplicate-01";
        PortScanEvent event = scan(instance, T0, 22, "0.0.0.0/0");
        double okBefore = counter("instanceguard.events.processed", "type", "PORT_SCAN", "outcome", "ok");
        double duplicateBefore = counter("instanceguard.events.processed", "type", "PORT_SCAN", "outcome", "duplicate");

        publish(event);
        awaitProcessed(event.eventId());
        publish(event);

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(counter("instanceguard.events.processed", "type", "PORT_SCAN", "outcome", "duplicate")
                    - duplicateBefore).isEqualTo(1.0);
            assertThat(counter("instanceguard.events.processed", "type", "PORT_SCAN", "outcome", "ok")
                    - okBefore).isEqualTo(1.0);
            assertThat(processedRow(event.eventId()).problemsAffected()).isEqualTo(1);
        });

        List<ProblemRow> problems = allProblems(instance);
        assertThat(problems).hasSize(1);
        assertThat(problems.getFirst().occurrenceCount()).isEqualTo(1);
    }

    @Test
    void recurringFindingRefreshesTheSameOpenProblemAndTracksFirstAndLastSeen() {
        String instance = "i-refresh-01";
        PortScanEvent first = scan(instance, T0, 22, "10.1.0.0/16"); // restricted: no finding
        PortScanEvent second = scan(instance, T0, 22, "0.0.0.0/0");
        PortScanEvent third = scan(instance, T0.plusSeconds(5), 22, "0.0.0.0/0");
        PortScanEvent fourth = scan(instance, T0.plusSeconds(10), 22, "::/0");

        publish(first);
        awaitProcessed(first.eventId());
        publish(second);
        awaitProcessed(second.eventId());
        UUID initialId = allProblems(instance).getFirst().id();

        publish(fourth);
        awaitProcessed(fourth.eventId());
        publish(third); // delivered after the newer event: last_seen_at must not move backwards
        awaitProcessed(third.eventId());

        List<ProblemRow> problems = allProblems(instance);
        assertThat(problems).hasSize(1);
        ProblemRow refreshed = problems.getFirst();
        assertThat(refreshed.id()).isEqualTo(initialId);
        assertThat(refreshed.occurrenceCount()).isEqualTo(3);
        assertThat(refreshed.firstSeenAt()).isEqualTo(T0);
        assertThat(refreshed.lastSeenAt()).isEqualTo(T0.plusSeconds(10));
        assertThat(refreshed.severity()).isEqualTo("CRITICAL");
        // Evidence reflects the newest finding by delivery order (third event, cidr 0.0.0.0/0).
        assertThat(refreshed.evidence()).containsEntry("cidr", "0.0.0.0/0");
        assertThat(processedRow(second.eventId()).problemsAffected()).isEqualTo(1);
        assertThat(processedRow(fourth.eventId()).problemsAffected()).isEqualTo(1);
    }

    @Test
    void closedProblemAllowsTheSameKeyToRecurAsANewOpenProblem() {
        String instance = "i-recur-01";
        PortScanEvent first = scan(instance, T0, 22, "0.0.0.0/0");
        publish(first);
        awaitProcessed(first.eventId());
        ProblemRow original = allProblems(instance).getFirst();
        assertThat(original.occurrenceCount()).isEqualTo(1);

        // Simulate problem-api resolving the problem.
        int updated = jdbcClient.sql("""
                        UPDATE detector.problems
                        SET status = 'RESOLVED', closed_at = now(), version = version + 1
                        WHERE id = :id
                        """)
                .param("id", original.id())
                .update();
        assertThat(updated).isEqualTo(1);

        PortScanEvent recurrence = scan(instance, T0.plusSeconds(60), 22, "0.0.0.0/0");
        publish(recurrence);
        awaitProcessed(recurrence.eventId());

        List<ProblemRow> afterRecurrence = allProblems(instance);
        assertThat(afterRecurrence).hasSize(2);
        ProblemRow closed = afterRecurrence.stream().filter(p -> p.status().equals("RESOLVED")).findFirst().orElseThrow();
        ProblemRow reopened = afterRecurrence.stream().filter(p -> p.status().equals("OPEN")).findFirst().orElseThrow();
        assertThat(closed.id()).isEqualTo(original.id());
        assertThat(closed.occurrenceCount()).isEqualTo(1);
        assertThat(reopened.id()).isNotEqualTo(original.id());
        assertThat(reopened.occurrenceCount()).isEqualTo(1);
        assertThat(reopened.firstSeenAt()).isEqualTo(T0.plusSeconds(60));

        PortScanEvent next = scan(instance, T0.plusSeconds(70), 22, "0.0.0.0/0");
        publish(next);
        awaitProcessed(next.eventId());

        List<ProblemRow> afterNext = allProblems(instance);
        assertThat(afterNext).hasSize(2);
        assertThat(afterNext.stream().filter(p -> p.id().equals(original.id())).findFirst().orElseThrow()
                .occurrenceCount()).isEqualTo(1);
        ProblemRow open = afterNext.stream().filter(p -> p.status().equals("OPEN")).findFirst().orElseThrow();
        assertThat(open.id()).isEqualTo(reopened.id());
        assertThat(open.occurrenceCount()).isEqualTo(2);
        assertThat(open.lastSeenAt()).isEqualTo(T0.plusSeconds(70));
    }

    @Test
    void sshBruteForceRaisesAtFiveFailuresAndEscalatesToCriticalAtTwenty() {
        String instance = "i-bruteforce-01";
        String sourceIp = "203.0.113.77";
        List<AuthLogEvent> attempts = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            attempts.add(auth(instance, sourceIp, false, T0, AuthService.SSH));
        }
        for (AuthLogEvent attempt : attempts) {
            publish(attempt);
        }
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(jdbcClient.sql("SELECT count(*) FROM detector.processed_events WHERE event_type = 'AUTH_LOG'")
                        .query(Integer.class).single()).isEqualTo(20));

        List<ProblemRow> problems = allProblems(instance);
        assertThat(problems).hasSize(1);
        ProblemRow problem = problems.getFirst();
        assertThat(problem.ruleCode()).isEqualTo("SSH_BRUTE_FORCE");
        assertThat(problem.dedupeKey()).isEqualTo("sourceIp:" + sourceIp);
        assertThat(problem.severity()).isEqualTo("CRITICAL");
        assertThat(problem.occurrenceCount()).isEqualTo(16); // attempts 5..20 each upserted
        assertThat(problem.firstSeenAt()).isEqualTo(T0);
        assertThat(problem.evidence())
                .containsEntry("sourceIp", sourceIp)
                .containsEntry("failedAttempts", 20)
                .containsEntry("criticalThreshold", 20);

        Integer totalFindings = jdbcClient.sql("""
                        SELECT sum(problems_affected) FROM detector.processed_events WHERE event_type = 'AUTH_LOG'
                        """)
                .query(Integer.class)
                .single();
        assertThat(totalFindings).isEqualTo(16);
    }

    @Test
    void packageInventoryRaisesForHighAndCriticalAdvisoriesAndEscalatesOnWorseEvidence() {
        String instance = "i-packages-01";
        PackageInventoryEvent first = new PackageInventoryEvent(UUID.randomUUID(), instance,
                SecurityEventType.PACKAGE_INVENTORY, T0, EventSchema.CURRENT_VERSION,
                new PackageInventoryPayload(List.of(
                        new InstalledPackage("openssl", "3.0.1", "3.0.2", List.of("CVE-2026-0001"), Severity.HIGH),
                        new InstalledPackage("bash", "5.2", "5.2.1", List.of("CVE-2026-0002"), Severity.CRITICAL),
                        new InstalledPackage("curl", "8.0.0", null, List.of("CVE-2026-0003"), Severity.MEDIUM),
                        new InstalledPackage("zlib", "1.3", null, List.of(), null))));

        publish(first);
        awaitProcessed(first.eventId());

        assertThat(processedRow(first.eventId()).problemsAffected()).isEqualTo(2);
        List<ProblemRow> afterFirst = allProblems(instance);
        assertThat(afterFirst).extracting(ProblemRow::dedupeKey)
                .containsExactlyInAnyOrder("package:openssl", "package:bash");
        ProblemRow openssl = problem(instance, "VULNERABLE_PACKAGE", "package:openssl");
        assertThat(openssl.severity()).isEqualTo("HIGH");
        assertThat(openssl.evidence())
                .containsEntry("package", "openssl")
                .containsEntry("installedVersion", "3.0.1")
                .containsEntry("latestVersion", "3.0.2")
                .containsEntry("cveIds", List.of("CVE-2026-0001"));
        assertThat(problem(instance, "VULNERABLE_PACKAGE", "package:bash").severity()).isEqualTo("CRITICAL");

        UUID opensslId = openssl.id();
        PackageInventoryEvent second = new PackageInventoryEvent(UUID.randomUUID(), instance,
                SecurityEventType.PACKAGE_INVENTORY, T0.plusSeconds(60), EventSchema.CURRENT_VERSION,
                new PackageInventoryPayload(List.of(
                        new InstalledPackage("openssl", "3.0.1", "3.0.3",
                                List.of("CVE-2026-0001", "CVE-2026-0010"), Severity.CRITICAL),
                        new InstalledPackage("sudo", "1.9.15", "1.9.16", List.of("CVE-2026-0011"), Severity.HIGH))));
        publish(second);
        awaitProcessed(second.eventId());
        assertThat(processedRow(second.eventId()).problemsAffected()).isEqualTo(2);

        List<ProblemRow> afterSecond = allProblems(instance);
        assertThat(afterSecond).hasSize(3);
        ProblemRow escalated = problem(instance, "VULNERABLE_PACKAGE", "package:openssl");
        assertThat(escalated.id()).isEqualTo(opensslId);
        assertThat(escalated.severity()).isEqualTo("CRITICAL");
        assertThat(escalated.occurrenceCount()).isEqualTo(2);
        assertThat(escalated.lastSeenAt()).isEqualTo(T0.plusSeconds(60));
        assertThat(escalated.evidence())
                .containsEntry("latestVersion", "3.0.3")
                .containsEntry("cveIds", List.of("CVE-2026-0001", "CVE-2026-0010"));
        assertThat(problem(instance, "VULNERABLE_PACKAGE", "package:sudo").severity()).isEqualTo("HIGH");
        assertThat(problem(instance, "VULNERABLE_PACKAGE", "package:bash").occurrenceCount()).isEqualTo(1);
    }

    @Test
    void insecureSshConfigProblemIsRefreshedAndSeverityFollowsLatestSnapshot() {
        String instance = "i-sshd-01";
        ConfigSnapshotEvent both = config(instance, true, true, T0);
        ConfigSnapshotEvent passwordOnly = config(instance, false, true, T0.plusSeconds(10));
        ConfigSnapshotEvent hardened = config(instance, false, false, T0.plusSeconds(20));

        publish(both);
        awaitProcessed(both.eventId());
        ProblemRow created = onlyProblem(instance);
        assertThat(created.ruleCode()).isEqualTo("INSECURE_SSH_CONFIG");
        assertThat(created.dedupeKey()).isEqualTo("ssh-config");
        assertThat(created.severity()).isEqualTo("HIGH");
        assertThat(created.evidence())
                .containsEntry("sshRootLoginPermitted", true)
                .containsEntry("sshPasswordAuthentication", true)
                .containsEntry("eventId", both.eventId().toString());

        publish(passwordOnly);
        awaitProcessed(passwordOnly.eventId());
        ProblemRow downgraded = onlyProblem(instance);
        assertThat(downgraded.id()).isEqualTo(created.id());
        assertThat(downgraded.severity()).isEqualTo("MEDIUM");
        assertThat(downgraded.occurrenceCount()).isEqualTo(2);
        assertThat(downgraded.lastSeenAt()).isEqualTo(T0.plusSeconds(10));

        publish(hardened);
        awaitProcessed(hardened.eventId());
        assertThat(processedRow(hardened.eventId()).problemsAffected()).isZero();
        ProblemRow unchanged = onlyProblem(instance);
        assertThat(unchanged.occurrenceCount()).isEqualTo(2);
        assertThat(unchanged.lastSeenAt()).isEqualTo(T0.plusSeconds(10));
    }

    @Test
    void disabledRuleInTheCatalogueIsSkippedUntilReenabled() {
        String instance = "i-disabled-01";
        try {
            SharedContainers.execute("UPDATE detector.rules SET enabled = FALSE WHERE code = 'SENSITIVE_PORT_EXPOSED'");
            ruleCatalogue.refresh();

            PortScanEvent event = new PortScanEvent(UUID.randomUUID(), instance, SecurityEventType.PORT_SCAN, T0,
                    EventSchema.CURRENT_VERSION, new PortScanPayload(List.of(
                    new PortExposure(22, TransportProtocol.TCP, "0.0.0.0/0"),
                    new PortExposure(5432, TransportProtocol.TCP, "0.0.0.0/0"))));
            publish(event);
            awaitProcessed(event.eventId());

            assertThat(allProblems(instance)).extracting(ProblemRow::ruleCode)
                    .containsExactly("SSH_OPEN_TO_WORLD");
        } finally {
            SharedContainers.execute("UPDATE detector.rules SET enabled = TRUE WHERE code = 'SENSITIVE_PORT_EXPOSED'");
            ruleCatalogue.refresh();
        }
    }

    // ── DLQ / retry behaviour ───────────────────────────────────────────────

    @Test
    void poisonMessageIsRejectedDirectlyToTheDeadLetterQueue() {
        String body = "{\"eventId\":\"not-json\"";
        double poisonBefore = counter("instanceguard.dlq.messages", "reason", "invalid_event");

        publishRaw(body, EventMessaging.routingKeyFor(SecurityEventType.PORT_SCAN));

        Message dead = awaitDlqMessage();
        assertThat(new String(dead.getBody(), StandardCharsets.UTF_8)).isEqualTo(body);
        assertThat(dead.getMessageProperties().getHeaders()).containsKey("x-death");
        assertThat(counter("instanceguard.dlq.messages", "reason", "invalid_event") - poisonBefore)
                .isEqualTo(1.0);
        assertThat(countProcessedEvents()).isZero();
        assertThat(totalProblems()).isZero();
    }

    @Test
    void transientFailureIsRetriedThreeTimesThenRepublishedToTheDeadLetterQueue() {
        String instance = "i-transient-01";
        PortScanEvent event = scan(instance, T0, 22, "0.0.0.0/0");
        String body = jsonMapper.writeValueAsString(event);
        doThrow(new DataAccessResourceFailureException("simulated database outage"))
                .when(eventProcessor).process(any(SecurityEvent.class));
        double exhaustedBefore = counter("instanceguard.dlq.messages", "reason", "retries_exhausted");

        publish(event);

        Message dead = awaitDlqMessage();
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                verify(eventProcessor, times(3)).process(any(SecurityEvent.class)));

        assertThat(new String(dead.getBody(), StandardCharsets.UTF_8)).isEqualTo(body);
        MessageProperties properties = dead.getMessageProperties();
        Object exceptionMessage = properties.getHeader(RepublishMessageRecoverer.X_EXCEPTION_MESSAGE);
        assertThat(String.valueOf(exceptionMessage)).contains("simulated database outage");
        assertThat((Object) properties.getHeader(RepublishMessageRecoverer.X_ORIGINAL_EXCHANGE))
                .isEqualTo(EventMessaging.EVENTS_EXCHANGE);
        assertThat((Object) properties.getHeader(RepublishMessageRecoverer.X_ORIGINAL_ROUTING_KEY))
                .isEqualTo(EventMessaging.routingKeyFor(SecurityEventType.PORT_SCAN));
        assertThat((Object) properties.getHeader(RepublishMessageRecoverer.X_EXCEPTION_STACKTRACE)).isNotNull();
        assertThat((Object) properties.getHeader(EventMessaging.FAILURE_HEADER))
                .isEqualTo("retries_exhausted");
        assertThat(counter("instanceguard.dlq.messages", "reason", "retries_exhausted") - exhaustedBefore)
                .isEqualTo(1.0);
        assertThat(countProcessedEvents()).isZero();
        assertThat(totalProblems()).isZero();
    }

    // ── observability ───────────────────────────────────────────────────────

    @Test
    void exposesHealthProbesAndPrometheusMetrics() throws Exception {
        PortScanEvent event = scan("i-metrics-01", T0, 22, "0.0.0.0/0");
        publish(event);
        awaitProcessed(event.eventId());
        publishRaw("{poison", EventMessaging.routingKeyFor(SecurityEventType.PORT_SCAN));
        awaitDlqMessage();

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
                .contains("instanceguard_events_processed_total")
                .contains("instanceguard_problems_changed_total")
                .contains("instanceguard_detection_duration_seconds_count")
                .contains("instanceguard_dlq_messages_total")
                .contains("application=\"detector-service\"");
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private void publish(SecurityEvent event) {
        String json = jsonMapper.writeValueAsString(event);
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        properties.setMessageId(event.eventId().toString());
        properties.setHeader("x-event-type", event.type().name());
        properties.setHeader("x-schema-version", event.schemaVersion());
        rabbitTemplate.send(EventMessaging.EVENTS_EXCHANGE, EventMessaging.routingKeyFor(event.type()),
                new Message(json.getBytes(StandardCharsets.UTF_8), properties));
    }

    private void publishRaw(String body, String routingKey) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        rabbitTemplate.send(EventMessaging.EVENTS_EXCHANGE, routingKey,
                new Message(body.getBytes(StandardCharsets.UTF_8), properties));
    }

    private Message awaitDlqMessage() {
        AtomicReference<Message> received = new AtomicReference<>();
        await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofMillis(100)).untilAsserted(() -> {
            if (received.get() == null) {
                received.set(rabbitTemplate.receive(EventMessaging.DEAD_LETTER_QUEUE, 250));
            }
            assertThat(received.get()).as("message in %s", EventMessaging.DEAD_LETTER_QUEUE).isNotNull();
        });
        return received.get();
    }

    private void awaitProcessed(UUID eventId) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(
                jdbcClient.sql("SELECT count(*) FROM detector.processed_events WHERE event_id = :id")
                        .param("id", eventId)
                        .query(Integer.class)
                        .single()).isEqualTo(1));
    }

    private ProcessedRow processedRow(UUID eventId) {
        return jdbcClient.sql("""
                        SELECT event_type, problems_affected
                        FROM detector.processed_events
                        WHERE event_id = :id
                        """)
                .param("id", eventId)
                .query((rs, rowNum) -> new ProcessedRow(rs.getString("event_type"), rs.getInt("problems_affected")))
                .single();
    }

    private int countProcessedEvents() {
        return jdbcClient.sql("SELECT count(*) FROM detector.processed_events").query(Integer.class).single();
    }

    private int totalProblems() {
        return jdbcClient.sql("SELECT count(*) FROM detector.problems").query(Integer.class).single();
    }

    private List<ProblemRow> allProblems(String instanceId) {
        return jdbcClient.sql("""
                        SELECT id, rule_code, severity, status, dedupe_key, occurrence_count,
                               first_seen_at, last_seen_at, closed_at, evidence::text AS evidence
                        FROM detector.problems
                        WHERE instance_id = :instanceId
                        ORDER BY rule_code, created_at, id
                        """)
                .param("instanceId", instanceId)
                .query(this::mapProblem)
                .list();
    }

    private ProblemRow onlyProblem(String instanceId) {
        List<ProblemRow> problems = allProblems(instanceId);
        assertThat(problems).hasSize(1);
        return problems.getFirst();
    }

    private ProblemRow problem(String instanceId, String ruleCode, String dedupeKey) {
        return allProblems(instanceId).stream()
                .filter(p -> p.ruleCode().equals(ruleCode) && p.dedupeKey().equals(dedupeKey))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No problem " + ruleCode + "/" + dedupeKey));
    }

    private ProblemRow mapProblem(ResultSet rs, int rowNum) throws SQLException {
        OffsetDateTime firstSeen = rs.getObject("first_seen_at", OffsetDateTime.class);
        OffsetDateTime lastSeen = rs.getObject("last_seen_at", OffsetDateTime.class);
        OffsetDateTime closedAt = rs.getObject("closed_at", OffsetDateTime.class);
        Map<String, Object> evidence = jsonMapper.readValue(
                rs.getString("evidence"), new TypeReference<Map<String, Object>>() {
                });
        return new ProblemRow(
                rs.getObject("id", UUID.class),
                rs.getString("rule_code"),
                rs.getString("severity"),
                rs.getString("status"),
                rs.getString("dedupe_key"),
                rs.getInt("occurrence_count"),
                firstSeen.toInstant(),
                lastSeen.toInstant(),
                closedAt == null ? null : closedAt.toInstant(),
                evidence);
    }

    private double counter(String name, String... tags) {
        Counter counter = meterRegistry.find(name).tags(tags).counter();
        return counter == null ? 0.0 : counter.count();
    }

    private static PortScanEvent scan(String instance, Instant occurredAt, int port, String cidr) {
        return new PortScanEvent(UUID.randomUUID(), instance, SecurityEventType.PORT_SCAN, occurredAt,
                EventSchema.CURRENT_VERSION,
                new PortScanPayload(List.of(new PortExposure(port, TransportProtocol.TCP, cidr))));
    }

    private static AuthLogEvent auth(String instance, String sourceIp, boolean success, Instant occurredAt,
                                     AuthService service) {
        return new AuthLogEvent(UUID.randomUUID(), instance, SecurityEventType.AUTH_LOG, occurredAt,
                EventSchema.CURRENT_VERSION, new AuthLogPayload(service, "root", sourceIp, success));
    }

    private static ConfigSnapshotEvent config(String instance, boolean rootLogin, boolean passwordAuth,
                                              Instant occurredAt) {
        return new ConfigSnapshotEvent(UUID.randomUUID(), instance, SecurityEventType.CONFIG_SNAPSHOT, occurredAt,
                EventSchema.CURRENT_VERSION, new ConfigSnapshotPayload(rootLogin, passwordAuth, true));
    }

    private record ProcessedRow(String eventType, int problemsAffected) {
    }

    private record ProblemRow(
            UUID id,
            String ruleCode,
            String severity,
            String status,
            String dedupeKey,
            int occurrenceCount,
            Instant firstSeenAt,
            Instant lastSeenAt,
            Instant closedAt,
            Map<String, Object> evidence
    ) {
    }
}
