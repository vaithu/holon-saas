package com.holonplatform.multitenant.quotas;

/**
 * Observation hook for quota enforcement.
 *
 * <p>A no-op by default so the quota service never depends on Micrometer at runtime, and so a
 * metrics backend that is down cannot turn an admitted reservation — or a legitimate
 * {@link com.holonplatform.multitenant.quotas.exception.QuotaExceededException} — into an
 * unrelated failure.
 *
 * @since 1.1.0
 */
public interface QuotaMetricsRecorder {

    /**
     * Records one reservation attempt.
     *
     * @param tenantId the tenant; may be null
     * @param key      the quota key; may be null
     * @param admitted whether the reservation was admitted
     * @param usage    the usage observed for the decision
     * @param limit    the effective limit, or a negative value for unlimited
     */
    void recordReservation(String tenantId, QuotaKey key, boolean admitted, long usage, long limit);

    /**
     * A recorder that drops everything.
     *
     * @return a no-op recorder; never null
     */
    static QuotaMetricsRecorder noop() {
        return (tenantId, key, admitted, usage, limit) -> { };
    }
}
