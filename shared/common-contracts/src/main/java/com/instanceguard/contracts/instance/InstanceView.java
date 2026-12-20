package com.instanceguard.contracts.instance;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Instance metadata exchanged between ingestion and problem-api (internal REST call), and
 * returned by the ingestion instance endpoints.
 */
public record InstanceView(
        String instanceId,
        String hostname,
        String region,
        String os,
        Map<String, String> tags,
        Instant registeredAt,
        Instant lastSeenAt
) {

    public InstanceView {
        tags = tags == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(tags));
    }
}
