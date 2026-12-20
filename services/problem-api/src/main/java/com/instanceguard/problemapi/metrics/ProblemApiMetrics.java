package com.instanceguard.problemapi.metrics;

import com.instanceguard.contracts.problem.ProblemStatus;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/** Domain counters exported by problem-api ({@code instanceguard.problem.status.changes}). */
@Component
public class ProblemApiMetrics {

    public static final String STATUS_CHANGES = "instanceguard.problem.status.changes";

    private final MeterRegistry meterRegistry;

    public ProblemApiMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    public void statusChanged(ProblemStatus toStatus) {
        Counter.builder(STATUS_CHANGES)
                .description("Problem status changes applied through problem-api")
                .tag("to", toStatus.name())
                .register(meterRegistry)
                .increment();
    }
}
