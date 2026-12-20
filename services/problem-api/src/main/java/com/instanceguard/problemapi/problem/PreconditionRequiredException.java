package com.instanceguard.problemapi.problem;

/** Raised when an optimistic-locking header is missing; mapped to {@code 428}. */
public class PreconditionRequiredException extends RuntimeException {

    public PreconditionRequiredException() {
        super("This request requires an If-Match header carrying the problem's current version, e.g. If-Match: \"3\"");
    }
}
