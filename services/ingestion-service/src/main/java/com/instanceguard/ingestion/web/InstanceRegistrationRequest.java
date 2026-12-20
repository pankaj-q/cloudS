package com.instanceguard.ingestion.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.Map;

/**
 * Body of {@code PUT /api/v1/instances/{instanceId}}. The instance id itself comes from the path,
 * so the payload and path can never disagree.
 */
public record InstanceRegistrationRequest(
        @NotBlank @Size(max = 255) String hostname,
        @NotBlank @Size(max = 64) String region,
        @NotBlank @Size(max = 128) String os,
        @Size(max = 32) Map<@NotBlank @Size(max = 64) String, @NotNull @Size(max = 256) String> tags
) {
}
