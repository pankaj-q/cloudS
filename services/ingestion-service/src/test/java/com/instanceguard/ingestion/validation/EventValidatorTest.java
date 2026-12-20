package com.instanceguard.ingestion.validation;

import com.instanceguard.contracts.event.AuthLogEvent;
import com.instanceguard.contracts.event.AuthLogPayload;
import com.instanceguard.contracts.event.AuthService;
import com.instanceguard.contracts.event.PortExposure;
import com.instanceguard.contracts.event.PortScanEvent;
import com.instanceguard.contracts.event.PortScanPayload;
import com.instanceguard.contracts.event.SecurityEvent;
import com.instanceguard.contracts.event.SecurityEventType;
import com.instanceguard.contracts.event.TransportProtocol;
import com.instanceguard.ingestion.config.IngestionProperties;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EventValidatorTest {

    private static final Instant NOW = Instant.parse("2026-12-20T10:00:00Z");
    private static final String INSTANCE_ID = "i-validator-01";

    private static ValidatorFactory validatorFactory;
    private static EventValidator eventValidator;

    @BeforeAll
    static void setUp() {
        validatorFactory = Validation.buildDefaultValidatorFactory();
        Validator validator = validatorFactory.getValidator();
        IngestionProperties properties = IngestionProperties.of(Duration.ofMinutes(5), Duration.ofDays(30));
        eventValidator = new EventValidator(validator, properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @AfterAll
    static void tearDown() {
        validatorFactory.close();
    }

    @Test
    void acceptsAValidPortScanAtTheCurrentTime() {
        assertThatCode(() -> eventValidator.validate(portScan(NOW, 22, "0.0.0.0/0")))
                .doesNotThrowAnyException();
    }

    @Test
    void acceptsEventsInsideTheClockSkewAndAgeBounds() {
        assertThatCode(() -> eventValidator.validate(portScan(NOW.plus(Duration.ofMinutes(5)), 22, "10.0.0.0/8")))
                .doesNotThrowAnyException();
        assertThatCode(() -> eventValidator.validate(portScan(NOW.minus(Duration.ofDays(30)), 22, "10.0.0.0/8")))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsEventsTooFarInTheFuture() {
        assertThatThrownBy(() -> eventValidator.validate(
                portScan(NOW.plus(Duration.ofMinutes(5)).plusSeconds(1), 22, "10.0.0.0/8")))
                .isInstanceOfSatisfying(RequestValidationException.class, ex ->
                        assertThat(fields(ex)).containsExactly("occurredAt"));
    }

    @Test
    void rejectsEventsOlderThanTheMaximumAge() {
        assertThatThrownBy(() -> eventValidator.validate(
                portScan(NOW.minus(Duration.ofDays(30)).minusSeconds(1), 22, "10.0.0.0/8")))
                .isInstanceOfSatisfying(RequestValidationException.class, ex ->
                        assertThat(fields(ex)).containsExactly("occurredAt"));
    }

    @Test
    void rejectsUnsupportedSchemaVersions() {
        SecurityEvent event = new PortScanEvent(
                UUID.randomUUID(), INSTANCE_ID, SecurityEventType.PORT_SCAN, NOW, 2,
                new PortScanPayload(List.of(new PortExposure(22, TransportProtocol.TCP, "0.0.0.0/0"))));

        assertThatThrownBy(() -> eventValidator.validate(event))
                .isInstanceOfSatisfying(RequestValidationException.class, ex -> {
                    assertThat(fields(ex)).containsExactly("schemaVersion");
                    assertThat(ex.violations().getFirst().message()).contains("unsupported schema version 2");
                });
    }

    @Test
    void reportsPayloadValidationViolationsWithStablePaths() {
        SecurityEvent event = new PortScanEvent(
                UUID.randomUUID(), INSTANCE_ID, SecurityEventType.PORT_SCAN, NOW, 1,
                new PortScanPayload(List.of(
                        new PortExposure(0, TransportProtocol.TCP, ""),
                        new PortExposure(70000, null, " "))));

        assertThatThrownBy(() -> eventValidator.validate(event))
                .isInstanceOfSatisfying(RequestValidationException.class, ex -> {
                    List<String> fields = ex.violations().stream().map(FieldViolation::field).toList();
                    assertThat(fields).contains(
                            "payload.ports[0].port",
                            "payload.ports[0].cidr",
                            "payload.ports[1].port",
                            "payload.ports[1].protocol",
                            "payload.ports[1].cidr");
                    // violations are sorted by field then message for deterministic responses
                    assertThat(ex.violations())
                            .extracting(FieldViolation::field)
                            .isSorted();
                });
    }

    @Test
    void rejectsInvalidInstanceIdAndMissingPayload() {
        SecurityEvent invalidId = new AuthLogEvent(
                UUID.randomUUID(), "Bad_ID", SecurityEventType.AUTH_LOG, NOW, 1,
                new AuthLogPayload(AuthService.SSH, "root", "203.0.113.9", false));
        assertThatThrownBy(() -> eventValidator.validate(invalidId))
                .isInstanceOfSatisfying(RequestValidationException.class, ex ->
                        assertThat(fields(ex)).containsExactly("instanceId"));

        SecurityEvent missingPayload = new PortScanEvent(
                UUID.randomUUID(), INSTANCE_ID, SecurityEventType.PORT_SCAN, NOW, 1, null);
        assertThatThrownBy(() -> eventValidator.validate(missingPayload))
                .isInstanceOfSatisfying(RequestValidationException.class, ex ->
                        assertThat(fields(ex)).containsExactly("payload"));
    }

    private static PortScanEvent portScan(Instant occurredAt, int port, String cidr) {
        return new PortScanEvent(
                UUID.randomUUID(), INSTANCE_ID, SecurityEventType.PORT_SCAN, occurredAt, 1,
                new PortScanPayload(List.of(new PortExposure(port, TransportProtocol.TCP, cidr))));
    }

    private static List<String> fields(RequestValidationException exception) {
        return exception.violations().stream()
                .map(FieldViolation::field)
                .collect(Collectors.toList());
    }
}
