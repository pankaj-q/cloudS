package com.instanceguard.contracts.event;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import java.time.Instant;
import java.util.UUID;

public record PackageInventoryEvent(
        @NotNull UUID eventId,
        @NotBlank @Pattern(regexp = EventSchema.INSTANCE_ID_REGEX) String instanceId,
        @NotNull SecurityEventType type,
        @NotNull Instant occurredAt,
        @Min(EventSchema.CURRENT_VERSION) int schemaVersion,
        @NotNull @Valid PackageInventoryPayload payload
) implements SecurityEvent {

    public PackageInventoryEvent {
        EventInvariants.requireType(type, SecurityEventType.PACKAGE_INVENTORY);
    }
}
