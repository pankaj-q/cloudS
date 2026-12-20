package com.instanceguard.ingestion.web;

import com.instanceguard.contracts.instance.InstanceView;
import com.instanceguard.ingestion.service.InstanceService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal, service-to-service endpoint used by problem-api to enrich problem details with
 * instance metadata. Never routed through the public gateway (see gateway config).
 */
@RestController
@RequestMapping("/internal/v1/instances")
public class InternalInstanceController {

    private final InstanceService instanceService;

    public InternalInstanceController(InstanceService instanceService) {
        this.instanceService = instanceService;
    }

    @GetMapping("/{instanceId}")
    public InstanceView get(@PathVariable String instanceId) {
        return instanceService.get(instanceId);
    }
}
