package com.instanceguard.contracts.event;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public record PackageInventoryPayload(
        @NotEmpty
        @Size(max = EventSchema.MAX_PACKAGES_PER_INVENTORY)
        List<@NotNull @Valid InstalledPackage> packages
) implements EventPayload {

    public PackageInventoryPayload {
        packages = packages == null ? null : Collections.unmodifiableList(new ArrayList<>(packages));
    }
}
