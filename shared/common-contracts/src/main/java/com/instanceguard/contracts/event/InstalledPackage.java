package com.instanceguard.contracts.event;

import com.instanceguard.contracts.problem.Severity;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * One installed package as reported by the instance's package inventory.
 *
 * @param latestVersion  newest available version, or {@code null} when unknown
 * @param cveIds         advisory identifiers affecting the installed version (never null)
 * @param maxCveSeverity highest severity among those advisories, or {@code null} when none
 */
public record InstalledPackage(
        @NotBlank @Size(max = 128) String name,
        @NotBlank @Size(max = 64) String version,
        @Size(max = 64) String latestVersion,
        @Size(max = EventSchema.MAX_CVE_IDS_PER_PACKAGE)
        List<@NotBlank @Size(max = 32) String> cveIds,
        Severity maxCveSeverity
) {

    public InstalledPackage {
        cveIds = cveIds == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(cveIds));
    }
}
