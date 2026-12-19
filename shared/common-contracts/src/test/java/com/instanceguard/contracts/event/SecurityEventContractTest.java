package com.instanceguard.contracts.event;

import com.instanceguard.contracts.problem.Severity;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecurityEventContractTest {

    private static final UUID EVENT_ID = UUID.fromString("2f1c9a4e-6a8b-4c1f-9f4e-0a1b2c3d4e5f");
    private static final Instant OCCURRED_AT = Instant.parse("2026-12-20T10:15:30.123456Z");
    private static final String INSTANCE_ID = "i-sim-01";

    private static JsonMapper mapper;
    private static Validator validator;

    @BeforeAll
    static void setUp() {
        mapper = JsonMapper.builder().build();
        validator = Validation.buildDefaultValidatorFactory().getValidator();
    }

    @Test
    void portScanEventSerializesTypeDiscriminatorAndRoundTrips() {
        var event = new PortScanEvent(EVENT_ID, INSTANCE_ID, SecurityEventType.PORT_SCAN, OCCURRED_AT,
                EventSchema.CURRENT_VERSION,
                new PortScanPayload(List.of(new PortExposure(22, TransportProtocol.TCP, "0.0.0.0/0"))));

        String json = mapper.writeValueAsString(event);

        assertThat(json)
                .contains("\"type\":\"PORT_SCAN\"")
                .contains("\"schemaVersion\":1")
                .contains("\"occurredAt\":\"2026-12-20T10:15:30.123456Z\"");
        SecurityEvent decoded = mapper.readValue(json, SecurityEvent.class);
        assertThat(decoded).isInstanceOf(PortScanEvent.class).isEqualTo(event);
        assertThat(decoded.occurredAt()).isEqualTo(OCCURRED_AT);
    }

    @Test
    void everyEventVariantRoundTripsPolymorphically() {
        List<SecurityEvent> events = List.of(
                new AuthLogEvent(EVENT_ID, INSTANCE_ID, SecurityEventType.AUTH_LOG, OCCURRED_AT,
                        EventSchema.CURRENT_VERSION,
                        new AuthLogPayload(AuthService.SSH, "root", "203.0.113.7", false)),
                new PackageInventoryEvent(EVENT_ID, INSTANCE_ID, SecurityEventType.PACKAGE_INVENTORY, OCCURRED_AT,
                        EventSchema.CURRENT_VERSION,
                        new PackageInventoryPayload(List.of(new InstalledPackage(
                                "openssl", "3.0.1", "3.0.14", List.of("CVE-2024-2511"), Severity.HIGH)))),
                new ConfigSnapshotEvent(EVENT_ID, INSTANCE_ID, SecurityEventType.CONFIG_SNAPSHOT, OCCURRED_AT,
                        EventSchema.CURRENT_VERSION,
                        new ConfigSnapshotPayload(true, false, null)));

        for (SecurityEvent event : events) {
            SecurityEvent decoded = mapper.readValue(mapper.writeValueAsString(event), SecurityEvent.class);

            assertThat(decoded).isEqualTo(event);
            assertThat(decoded.payload()).isInstanceOf(event.payload().getClass());
            assertThat(validator.validate(decoded)).isEmpty();
        }
    }

    @Test
    void unknownEventTypeIsRejected() {
        String json = """
                {
                  "eventId": "2f1c9a4e-6a8b-4c1f-9f4e-0a1b2c3d4e5f",
                  "instanceId": "i-sim-01",
                  "type": "KERNEL_MODULE",
                  "occurredAt": "2026-12-20T10:15:30Z",
                  "schemaVersion": 1,
                  "payload": {}
                }
                """;

        assertThatThrownBy(() -> mapper.readValue(json, SecurityEvent.class))
                .isInstanceOf(Exception.class)
                .hasMessageContaining("KERNEL_MODULE");
    }

    @Test
    void payloadMismatchingDeclaredTypeIsRejected() {
        String json = """
                {
                  "eventId": "2f1c9a4e-6a8b-4c1f-9f4e-0a1b2c3d4e5f",
                  "instanceId": "i-sim-01",
                  "type": "AUTH_LOG",
                  "occurredAt": "2026-12-20T10:15:30Z",
                  "schemaVersion": 1,
                  "payload": { "ports": [ { "port": 22, "protocol": "TCP", "cidr": "0.0.0.0/0" } ] }
                }
                """;

        assertThatThrownBy(() -> mapper.readValue(json, SecurityEvent.class))
                .isInstanceOf(Exception.class);
    }

    @Test
    void invalidEnvelopeAndPayloadFieldsAreReported() {
        var event = new PortScanEvent(
                EVENT_ID,
                "NOT_A_VALID_ID",
                SecurityEventType.PORT_SCAN,
                OCCURRED_AT,
                0,
                new PortScanPayload(List.of(new PortExposure(70_000, null, " "))));

        Set<String> violatedPaths = paths(event);

        assertThat(violatedPaths).contains(
                "instanceId",
                "schemaVersion",
                "payload.ports[0].port",
                "payload.ports[0].protocol",
                "payload.ports[0].cidr");
    }

    @Test
    void nullPayloadAndNullListElementsAreReported() {
        var missingPayload = new ConfigSnapshotEvent(
                EVENT_ID, INSTANCE_ID, SecurityEventType.CONFIG_SNAPSHOT, OCCURRED_AT, 1, null);
        var nullPort = new PortScanEvent(
                EVENT_ID, INSTANCE_ID, SecurityEventType.PORT_SCAN, OCCURRED_AT, 1,
                new PortScanPayload(java.util.Collections.singletonList(null)));

        assertThat(paths(missingPayload)).contains("payload");
        assertThat(paths(nullPort)).contains("payload.ports[0].<list element>");
    }

    @Test
    void payloadCollectionsAreDefensivelyCopiedAndUnmodifiable() {
        var ports = new ArrayList<>(List.of(new PortExposure(22, TransportProtocol.TCP, "0.0.0.0/0")));
        var payload = new PortScanPayload(ports);
        ports.clear();

        assertThat(payload.ports()).hasSize(1);
        assertThatThrownBy(() -> payload.ports().add(new PortExposure(80, TransportProtocol.TCP, "0.0.0.0/0")))
                .isInstanceOf(UnsupportedOperationException.class);

        var pkg = new InstalledPackage("openssl", "3.0.1", null, null, null);
        assertThat(pkg.cveIds()).isEmpty();
        assertThatThrownBy(() -> pkg.cveIds().add("CVE-2024-2511"))
                .isInstanceOf(UnsupportedOperationException.class);

        assertThatCode(() -> new InstalledPackage("openssl", "3.0.1", null,
                Arrays.asList("CVE-2024-2511", null), null))
                .doesNotThrowAnyException();
    }

    @Test
    void mismatchedDiscriminatorIsRejectedAtConstruction() {
        assertThatThrownBy(() -> new AuthLogEvent(
                EVENT_ID, INSTANCE_ID, SecurityEventType.PORT_SCAN, OCCURRED_AT, 1,
                new AuthLogPayload(AuthService.SSH, "root", "203.0.113.7", false)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("AUTH_LOG");
    }

    private static Set<String> paths(SecurityEvent event) {
        return validator.validate(event).stream()
                .map(v -> v.getPropertyPath().toString())
                .collect(Collectors.toSet());
    }
}
