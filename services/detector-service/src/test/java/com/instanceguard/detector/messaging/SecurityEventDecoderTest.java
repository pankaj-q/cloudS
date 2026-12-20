package com.instanceguard.detector.messaging;

import com.instanceguard.contracts.event.EventSchema;
import com.instanceguard.contracts.event.PortExposure;
import com.instanceguard.contracts.event.PortScanEvent;
import com.instanceguard.contracts.event.PortScanPayload;
import com.instanceguard.contracts.event.SecurityEvent;
import com.instanceguard.contracts.event.SecurityEventType;
import com.instanceguard.contracts.event.TransportProtocol;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecurityEventDecoderTest {

    private static JsonMapper jsonMapper;
    private static ValidatorFactory validatorFactory;
    private static SecurityEventDecoder decoder;

    @BeforeAll
    static void setUp() {
        jsonMapper = JsonMapper.builder().build();
        validatorFactory = Validation.buildDefaultValidatorFactory();
        decoder = new SecurityEventDecoder(jsonMapper, validatorFactory.getValidator());
    }

    @AfterAll
    static void tearDown() {
        validatorFactory.close();
    }

    @Test
    void decodesAValidEventWithoutTrustingJavaTypeHeaders() {
        SecurityEvent event = validScan();
        Message message = message(jsonMapper.writeValueAsString(event));
        message.getMessageProperties().setHeader("__TypeId__", "java.lang.Runtime"); // ignored

        SecurityEvent decoded = decoder.decode(message);

        assertThat(decoded).isEqualTo(event);
    }

    @Test
    void rejectsEmptyBodiesAndMalformedJson() {
        assertThatThrownBy(() -> decoder.decode(message("")))
                .isInstanceOf(PoisonMessageException.class)
                .hasMessageContaining("empty");
        assertThatThrownBy(() -> decoder.decode(message("{not json")))
                .isInstanceOf(PoisonMessageException.class)
                .hasMessageContaining("not a valid SecurityEvent JSON");
    }

    @Test
    void rejectsUnknownEventTypesAndMissingEnvelopeFields() {
        String body = jsonMapper.writeValueAsString(validScan())
                .replace("\"PORT_SCAN\"", "\"UNKNOWN_TYPE\"");
        assertThatThrownBy(() -> decoder.decode(message(body)))
                .isInstanceOf(PoisonMessageException.class);

        String missingId = """
                {"instanceId":"i-test-01","type":"PORT_SCAN","occurredAt":"2026-12-20T10:00:00Z",
                 "schemaVersion":1,"payload":{"ports":[{"port":22,"protocol":"TCP","cidr":"0.0.0.0/0"}]}}
                """;
        assertThatThrownBy(() -> decoder.decode(message(missingId)))
                .isInstanceOf(PoisonMessageException.class)
                .hasMessageContaining("eventId");
    }

    @Test
    void rejectsPayloadsThatViolateContractBounds() {
        String invalidPort = """
                {"eventId":"%s","instanceId":"i-test-01","type":"PORT_SCAN",
                 "occurredAt":"2026-12-20T10:00:00Z","schemaVersion":1,
                 "payload":{"ports":[{"port":0,"protocol":"TCP","cidr":"0.0.0.0/0"}]}}
                """.formatted(UUID.randomUUID());
        assertThatThrownBy(() -> decoder.decode(message(invalidPort)))
                .isInstanceOf(PoisonMessageException.class)
                .hasMessageContaining("payload.ports[0].port");

        String emptyPorts = """
                {"eventId":"%s","instanceId":"i-test-01","type":"PORT_SCAN",
                 "occurredAt":"2026-12-20T10:00:00Z","schemaVersion":1,"payload":{"ports":[]}}
                """.formatted(UUID.randomUUID());
        assertThatThrownBy(() -> decoder.decode(message(emptyPorts)))
                .isInstanceOf(PoisonMessageException.class)
                .hasMessageContaining("payload.ports");
    }

    @Test
    void rejectsUnsupportedSchemaVersionsEvenWhenTheRestOfTheEnvelopeIsValid() {
        String body = jsonMapper.writeValueAsString(validScan())
                .replace("\"schemaVersion\":1", "\"schemaVersion\":2");
        assertThatThrownBy(() -> decoder.decode(message(body)))
                .isInstanceOf(PoisonMessageException.class)
                .hasMessageContaining("unsupported schema version 2");
    }

    @Test
    void rejectsJsonNull() {
        assertThatThrownBy(() -> decoder.decode(message("null")))
                .isInstanceOf(PoisonMessageException.class);
    }

    private static SecurityEvent validScan() {
        return new PortScanEvent(UUID.randomUUID(), "i-test-01", SecurityEventType.PORT_SCAN,
                Instant.parse("2026-12-20T10:00:00Z"), EventSchema.CURRENT_VERSION,
                new PortScanPayload(List.of(new PortExposure(22, TransportProtocol.TCP, "0.0.0.0/0"))));
    }

    private static Message message(String body) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        return new Message(body.getBytes(StandardCharsets.UTF_8), properties);
    }
}
