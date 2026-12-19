package com.instanceguard.contracts.security;

/**
 * Roles carried in the {@code role} JWT claim.
 *
 * <ul>
 *   <li>{@link #ADMIN} / {@link #VIEWER}: authenticated problem-api users.</li>
 *   <li>{@link #AGENT}: monitored-instance identity allowed to submit events to ingestion.</li>
 * </ul>
 */
public enum UserRole {
    ADMIN,
    VIEWER,
    AGENT
}
