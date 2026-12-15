package com.holonplatform.multitenant.audit.internal;

import com.holonplatform.multitenant.audit.AuditEntry;
import com.holonplatform.multitenant.audit.AuditMetricsRecorder;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.Objects;

/**
 * Micrometer-backed {@link AuditMetricsRecorder}.
 *
 * <p>Publishes {@code holon.tenant.audit.entries} tagged by {@code action} and {@code severity}
 * — both bounded enum vocabularies, so the tag cardinality cannot grow with tenant or subject
 * count. Per-tenant breakdowns belong on the export/integrity APIs, not on a metric.
 *
 * <p>Only instantiated when Micrometer and a {@code MeterRegistry} are present; the class is
 * referenced solely from the auto-configuration's conditional nested configuration.
 *
 * @since 1.1.0
 */
public class MicrometerAuditMetricsRecorder implements AuditMetricsRecorder {

    public static final String METRIC_NAME = "holon.tenant.audit.entries";

    private final MeterRegistry meterRegistry;

    public MicrometerAuditMetricsRecorder(MeterRegistry meterRegistry) {
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
    }

    @Override
    public void recordEntry(AuditEntry entry) {
        String action = entry.getAction() != null ? entry.getAction().name() : "UNKNOWN";
        String severity = entry.getSeverity() != null ? entry.getSeverity().name() : "UNKNOWN";
        Counter.builder(METRIC_NAME)
                .description("Audit entries written")
                .tag("action", action)
                .tag("severity", severity)
                .register(meterRegistry)
                .increment();
    }
}
