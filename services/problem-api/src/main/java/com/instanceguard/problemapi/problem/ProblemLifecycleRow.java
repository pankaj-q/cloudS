package com.instanceguard.problemapi.problem;

import com.instanceguard.contracts.problem.ProblemStatus;

import java.util.UUID;

/** Minimal lifecycle projection used by the optimistic-lock status transition. */
public record ProblemLifecycleRow(UUID id, ProblemStatus status, long version) {
}
