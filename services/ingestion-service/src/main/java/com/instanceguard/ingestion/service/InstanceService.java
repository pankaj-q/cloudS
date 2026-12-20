package com.instanceguard.ingestion.service;

import com.instanceguard.contracts.event.EventSchema;
import com.instanceguard.contracts.instance.InstanceView;
import com.instanceguard.ingestion.domain.Instance;
import com.instanceguard.ingestion.domain.InstanceNotFoundException;
import com.instanceguard.ingestion.persistence.InstanceRepository;
import com.instanceguard.ingestion.validation.FieldViolation;
import com.instanceguard.ingestion.validation.RequestValidationException;
import com.instanceguard.ingestion.web.InstanceRegistrationRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Service
public class InstanceService {

    private static final Pattern INSTANCE_ID_PATTERN = Pattern.compile(EventSchema.INSTANCE_ID_REGEX);

    private final InstanceRepository instanceRepository;
    private final Validator validator;
    private final Clock clock;

    public InstanceService(InstanceRepository instanceRepository, Validator validator, Clock clock) {
        this.instanceRepository = instanceRepository;
        this.validator = validator;
        this.clock = clock;
    }

    /** Idempotently registers or updates an instance identified by its path parameter. */
    @PreAuthorize("hasAnyRole('AGENT', 'ADMIN')")
    public InstanceView register(String instanceId, InstanceRegistrationRequest request) {
        List<FieldViolation> violations = new ArrayList<>();
        if (instanceId == null || !INSTANCE_ID_PATTERN.matcher(instanceId).matches()) {
            violations.add(new FieldViolation("instanceId",
                    "must be 2-63 characters of lowercase letters, digits, or hyphens and start with a letter or digit"));
        }
        for (ConstraintViolation<InstanceRegistrationRequest> violation : validator.validate(request)) {
            violations.add(new FieldViolation(violation.getPropertyPath().toString(), violation.getMessage()));
        }
        if (!violations.isEmpty()) {
            violations.sort(Comparator.comparing(FieldViolation::field).thenComparing(FieldViolation::message));
            throw new RequestValidationException(violations);
        }

        Map<String, String> tags = request.tags() == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(request.tags()));
        Instant now = clock.instant();
        Instance saved = instanceRepository.upsert(
                instanceId, request.hostname().trim(), request.region().trim(), request.os().trim(), tags, now);
        return saved.toView();
    }

    @PreAuthorize("hasAnyRole('ADMIN', 'VIEWER')")
    public InstanceView get(String instanceId) {
        return instanceRepository.findById(instanceId)
                .map(Instance::toView)
                .orElseThrow(() -> new InstanceNotFoundException(instanceId));
    }
}
