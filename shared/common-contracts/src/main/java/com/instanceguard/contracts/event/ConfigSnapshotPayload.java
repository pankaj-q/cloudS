package com.instanceguard.contracts.event;

import jakarta.validation.constraints.NotNull;

/**
 * SSH daemon configuration captured by the instance agent.
 *
 * @param diskEncrypted optional; not every image reports it
 */
public record ConfigSnapshotPayload(
        @NotNull Boolean sshRootLoginPermitted,
        @NotNull Boolean sshPasswordAuthentication,
        Boolean diskEncrypted
) implements EventPayload {
}
