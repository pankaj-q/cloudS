package com.instanceguard.contracts.problem;

/**
 * Lifecycle of a problem. OPEN problems are never duplicated for the same
 * (instance, rule, dedupe key); RESOLVED and DISMISSED are terminal states.
 */
public enum ProblemStatus {
    OPEN,
    RESOLVED,
    DISMISSED
}
