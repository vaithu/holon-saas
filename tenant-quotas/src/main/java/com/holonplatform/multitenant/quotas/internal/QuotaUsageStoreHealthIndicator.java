package com.holonplatform.multitenant.quotas.internal;

import com.holonplatform.multitenant.quotas.QuotaUsageCounterStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

import java.util.Objects;

/**
 * Actuator health indicator for the shared quota usage counter store.
 *
 * <p>Answers whether the quota ledger is reachable. A {@code DOWN} here means quota enforcement
 * is failing closed (every reservation is refused) — the failure is otherwise invisible until a
 * user reports that nothing can be created.
 *
 * <p>The probe delegates to {@link QuotaUsageCounterStore#isReachable()}, which already swallows
 * its own failures; this class additionally catches anything unexpected, because an exception
 * escaping a health indicator turns the whole health endpoint into a 500 instead of reporting the
 * one component that is broken.
 *
 * @since 1.1.0
 */
public class QuotaUsageStoreHealthIndicator implements HealthIndicator {

    private static final Logger log = LoggerFactory.getLogger(QuotaUsageStoreHealthIndicator.class);

    private final QuotaUsageCounterStore counterStore;

    public QuotaUsageStoreHealthIndicator(QuotaUsageCounterStore counterStore) {
        this.counterStore = Objects.requireNonNull(counterStore, "counterStore must not be null");
    }

    @Override
    public Health health() {
        try {
            boolean reachable = counterStore.isReachable();
            if (reachable) {
                return Health.up()
                        .withDetail("store", counterStore.getClass().getSimpleName())
                        .build();
            }
            return Health.down()
                    .withDetail("store", counterStore.getClass().getSimpleName())
                    .withDetail("error", "Quota usage counter store did not answer")
                    .build();
        } catch (Exception e) {
            log.debug("Quota usage counter store health probe failed: {}", e.getMessage());
            return Health.down()
                    .withDetail("store", counterStore.getClass().getSimpleName())
                    .withDetail("error", e.getClass().getSimpleName() + ": " + e.getMessage())
                    .build();
        }
    }
}
