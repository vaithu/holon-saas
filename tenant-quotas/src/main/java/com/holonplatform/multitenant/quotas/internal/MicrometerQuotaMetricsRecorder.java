package com.holonplatform.multitenant.quotas.internal;

import com.holonplatform.multitenant.quotas.QuotaKey;
import com.holonplatform.multitenant.quotas.QuotaMetricsRecorder;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Micrometer-backed {@link QuotaMetricsRecorder}.
 *
 * <p>Publishes two meters:
 * <ul>
 *   <li>{@code holon.tenant.quota.reservations} — counter, tagged by {@code quota} (a bounded
 *       vocabulary: the registered definitions) and {@code outcome}
 *       ({@code admitted}/{@code denied}). This is the number an alert is written against:
 *       "denied" climbing means a plan is being hit, or a limit is wrong.</li>
 *   <li>{@code holon.tenant.quota.usage} — gauge of the last observed usage, tagged by
 *       {@code tenant} and {@code quota}. Cardinality is tenants × registered quota definitions,
 *       which is bounded by the deployment's own tenant count; the observation is refreshed on
 *       every reservation and by the reconciliation job, so it is accurate even when no
 *       reservation happens on this instance.</li>
 * </ul>
 *
 * @since 1.1.0
 */
public class MicrometerQuotaMetricsRecorder implements QuotaMetricsRecorder {

    public static final String RESERVATIONS_METRIC = "holon.tenant.quota.reservations";
    public static final String USAGE_METRIC = "holon.tenant.quota.usage";

    private final MeterRegistry meterRegistry;

    /** tenant:quota → gauge holder, so a re-registration reuses the same meter. */
    private final ConcurrentHashMap<String, AtomicLong> usageGauges = new ConcurrentHashMap<>();

    public MicrometerQuotaMetricsRecorder(MeterRegistry meterRegistry) {
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
    }

    @Override
    public void recordReservation(String tenantId, QuotaKey key, boolean admitted, long usage, long limit) {
        String quota = key != null ? key.key() : "unknown";
        Counter.builder(RESERVATIONS_METRIC)
                .description("Quota reservations by outcome")
                .tag("quota", quota)
                .tag("outcome", admitted ? "admitted" : "denied")
                .register(meterRegistry)
                .increment();
        if (tenantId == null || tenantId.isBlank()) {
            return;
        }
        String id = tenantId + ':' + quota;
        AtomicLong holder = usageGauges.computeIfAbsent(id, ignored -> {
            AtomicLong value = new AtomicLong();
            Gauge.builder(USAGE_METRIC, value, AtomicLong::doubleValue)
                    .description("Last observed quota usage")
                    .tags("tenant", tenantId, "quota", quota)
                    .register(meterRegistry);
            return value;
        });
        holder.set(usage);
    }
}
