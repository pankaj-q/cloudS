package com.instanceguard.contracts.event;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * A single authentication attempt observed on the instance.
 */
public record AuthLogPayload(
        @NotNull AuthService service,
        @NotBlank @Size(max = 128) String username,
        @NotBlank @Pattern(regexp = EventSchema.IP_ADDRESS_REGEX) String sourceIp,
        boolean success
) implements EventPayload {
}
