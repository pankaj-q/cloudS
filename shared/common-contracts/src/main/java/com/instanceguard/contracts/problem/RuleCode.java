package com.instanceguard.contracts.problem;

/**
 * Stable codes for detector rules and the problems they raise.
 *
 * <p>The code is persisted on problems and used as part of the dedupe key, so values must not be
 * renamed without a data migration.
 */
public enum RuleCode {
    SSH_OPEN_TO_WORLD,
    SENSITIVE_PORT_EXPOSED,
    SSH_BRUTE_FORCE,
    VULNERABLE_PACKAGE,
    INSECURE_SSH_CONFIG
}
