package com.instanceguard.contracts.event;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public record PortScanPayload(
        @NotEmpty
        @Size(max = EventSchema.MAX_PORTS_PER_SCAN)
        List<@NotNull @Valid PortExposure> ports
) implements EventPayload {

    public PortScanPayload {
        ports = ports == null ? null : Collections.unmodifiableList(new ArrayList<>(ports));
    }
}
