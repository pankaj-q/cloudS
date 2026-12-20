package com.instanceguard.problemapi.problem;

import com.instanceguard.contracts.problem.ProblemStatus;

/** Raised when a status change is not {@code OPEN -> RESOLVED|DISMISSED}; mapped to {@code 409}. */
public class InvalidTransitionException extends RuntimeException {

    private final ProblemStatus currentStatus;
    private final ProblemStatus targetStatus;

    public InvalidTransitionException(ProblemStatus currentStatus, ProblemStatus targetStatus) {
        super("Cannot change a problem from " + currentStatus + " to " + targetStatus
                + "; only OPEN problems can be resolved or dismissed");
        this.currentStatus = currentStatus;
        this.targetStatus = targetStatus;
    }

    public ProblemStatus currentStatus() {
        return currentStatus;
    }

    public ProblemStatus targetStatus() {
        return targetStatus;
    }
}
