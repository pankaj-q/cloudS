package com.instanceguard.ingestion.domain;

public class InstanceNotFoundException extends RuntimeException {

    public InstanceNotFoundException(String instanceId) {
        super("Instance '" + instanceId + "' is not registered");
    }
}
