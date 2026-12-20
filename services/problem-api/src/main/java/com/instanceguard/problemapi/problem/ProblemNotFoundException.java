package com.instanceguard.problemapi.problem;

import java.util.UUID;

/** Raised when a problem id does not exist; mapped to {@code 404 PROBLEM_NOT_FOUND}. */
public class ProblemNotFoundException extends RuntimeException {

    private final UUID problemId;

    public ProblemNotFoundException(UUID problemId) {
        super("Problem " + problemId + " was not found");
        this.problemId = problemId;
    }

    public UUID problemId() {
        return problemId;
    }
}
