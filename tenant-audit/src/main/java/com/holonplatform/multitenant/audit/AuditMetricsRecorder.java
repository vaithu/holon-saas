package com.holonplatform.multitenant.audit;

/**
 * Sink for audit-trail metrics, decoupled from Micrometer so the audit service never has a
 * hard dependency on a metrics implementation. The framework's auto-configuration registers a
 * Micrometer-backed recorder when a {@code MeterRegistry} bean exists and a no-op recorder
 * otherwise.
 *
 * @since 1.1.0
 */
@FunctionalInterface
public interface AuditMetricsRecorder {

    /** Called once for every audit entry that was persisted. */
    void recordEntry(AuditEntry entry);

    /** A recorder that discards every measurement. */
    static AuditMetricsRecorder noop() {
        return entry -> {
            // intentionally empty
        };
    }
}
