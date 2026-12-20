package com.instanceguard.ingestion.domain;

import com.instanceguard.contracts.instance.InstanceView;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** A registered compute instance (ingestion schema). */
public record Instance(
        String instanceId,
        String hostname,
        String region,
        String os,
        Map<String, String> tags,
        Instant registeredAt,
        Instant lastSeenAt
) {

    public Instance {
        tags = tags == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(tags));
    }

    public InstanceView toView() {
        return new InstanceView(instanceId, hostname, region, os, tags, registeredAt, lastSeenAt);
    }
}
