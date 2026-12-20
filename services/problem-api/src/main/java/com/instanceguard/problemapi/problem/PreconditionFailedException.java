package com.instanceguard.problemapi.problem;

/** Raised when {@code If-Match} does not match the stored version; mapped to {@code 412}. */
public class PreconditionFailedException extends RuntimeException {

    private final long currentVersion;
    private final long suppliedVersion;

    public PreconditionFailedException(long currentVersion, long suppliedVersion) {
        super("Problem was modified concurrently (current version " + currentVersion
                + ", supplied version " + suppliedVersion + "); reload and retry");
        this.currentVersion = currentVersion;
        this.suppliedVersion = suppliedVersion;
    }

    public long currentVersion() {
        return currentVersion;
    }

    public long suppliedVersion() {
        return suppliedVersion;
    }
}
