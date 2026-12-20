package com.instanceguard.problemapi.problem;

import com.instanceguard.contracts.problem.ProblemStatus;

import java.util.UUID;

/** Outcome of a committed status change. */
public record StatusChangeResult(UUID problemId, ProblemStatus fromStatus, ProblemStatus toStatus, long version) {
}
