package com.holonplatform.multitenant.limits;

/**
 * Observation hook for rate-limit rejections.
 *
 * <p>Split out as a no-op-by-default interface for the same reason as the audit recorder: the
 * limiter and the HTTP handler must not depend on Micrometer at runtime, and a metrics backend
 * that is down must never turn a {@code 429} into a {@code 500}.
 *
 * @since 1.1.0
 */
public interface RateLimitMetricsRecorder {

    /**
     * Records a rejection that was surfaced to the caller.
     *
     * @param limitKey the key that rejected the request (may be a scoped key); may be null
     * @param result   the denial result; may be null
     */
    void recordRejection(String limitKey, RateLimitResult result);

    /**
     * A recorder that drops everything: the default when Micrometer is not on the classpath.
     *
     * @return a no-op recorder; never null
     */
    static RateLimitMetricsRecorder noop() {
        return (limitKey, result) -> { };
    }
}
