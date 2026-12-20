package com.instanceguard.ingestion.web;

import com.instanceguard.contracts.instance.InstanceView;
import com.instanceguard.ingestion.service.InstanceService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;

@RestController
@RequestMapping("/api/v1/instances")
public class InstanceController {

    private final InstanceService instanceService;

    public InstanceController(InstanceService instanceService) {
        this.instanceService = instanceService;
    }

    /**
     * Idempotent registration or metadata update. Returns 200 with the stored instance; the
     * caller may repeat it safely (for example on agent restart).
     */
    @PutMapping("/{instanceId}")
    public ResponseEntity<InstanceView> register(
            @PathVariable String instanceId, @RequestBody InstanceRegistrationRequest request) {
        InstanceView saved = instanceService.register(instanceId, request);
        URI location = ServletUriComponentsBuilder.fromCurrentRequest().build().toUri();
        return ResponseEntity.ok().location(location).body(saved);
    }
}
