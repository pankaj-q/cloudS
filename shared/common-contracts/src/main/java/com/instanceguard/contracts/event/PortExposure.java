package com.instanceguard.contracts.event;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * One listening port observed on an instance.
 *
 * @param cidr network range allowed to reach the port, e.g. {@code 0.0.0.0/0}, {@code ::/0},
 *             or a restricted range. Rules decide whether that exposure is world-open.
 */
public record PortExposure(
        @Min(1) @Max(65535) int port,
        @NotNull TransportProtocol protocol,
        @NotBlank @Size(max = 64) String cidr
) {
}
