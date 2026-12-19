package com.instanceguard.contracts.event;

/**
 * Versioning and size limits of the security event wire contract.
 *
 * <p>Events are immutable facts emitted by instances and are stored as JSONB. The limits are
 * enforced at validation time so that a single event can never carry an unbounded payload.
 */
public final class EventSchema {

    /** Only schema version understood by every service. Bump on breaking payload changes. */
    public static final int CURRENT_VERSION = 1;

    /** Lowercase slug: {@code [a-z0-9][a-z0-9-]{1,62}}. */
    public static final String INSTANCE_ID_REGEX = "^[a-z0-9][a-z0-9-]{1,62}$";

    /** Format guard for IPv4/IPv6 literals; semantic checks belong to the rules. */
    public static final String IP_ADDRESS_REGEX = "^[0-9a-fA-F:.]{2,45}$";

    public static final int MAX_PORTS_PER_SCAN = 256;
    public static final int MAX_PACKAGES_PER_INVENTORY = 200;
    public static final int MAX_CVE_IDS_PER_PACKAGE = 16;

    private EventSchema() {
    }
}
