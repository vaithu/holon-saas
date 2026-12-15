package com.holonplatform.multitenant.limits.internal;

import com.holonplatform.multitenant.limits.RateLimitMetricsRecorder;
import com.holonplatform.multitenant.limits.RateLimitResult;
import com.holonplatform.multitenant.limits.ScopedRateLimitKeys;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.Objects;

/**
 * Micrometer-backed {@link RateLimitMetricsRecorder}.
 *
 * <p>Publishes {@code holon.tenant.rate-limit.rejections} tagged by {@code key}. The hook is the
 * rejection, not the attempt: clusters admit requests by the million and rejections are rare, so
 * counting only rejections keeps the metric cheap on the hot path while still giving the number
 * an alert is written against. The tag is the configured base key, not the scoped key — tagging
 * by user id or IP would create an unbounded number of time series.
 *
 * @since 1.1.0
 */
public class MicrometerRateLimitMetricsRecorder implements RateLimitMetricsRecorder {

    public static final String METRIC_NAME = "holon.tenant.rate-limit.rejections";

    private final MeterRegistry meterRegistry;

    public MicrometerRateLimitMetricsRecorder(MeterRegistry meterRegistry) {
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
    }

    @Override
    public void recordRejection(String limitKey, RateLimitResult result) {
        String baseKey = limitKey != null ? ScopedRateLimitKeys.baseKey(limitKey) : "unknown";
        Counter.builder(METRIC_NAME)
                .description("Rate-limited requests rejected with HTTP 429")
                .tag("key", baseKey)
                .register(meterRegistry)
                .increment();
    }
}
