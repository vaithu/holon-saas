package com.holonplatform.multitenant.quotas.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Spring scheduling trigger for {@link QuotaReconciliationJob}.
 *
 * <p>Registered only when {@code holon.tenant.quotas.reconciliation.enabled=true} and a
 * {@code JobLock} bean exists. Enabling it on every instance is safe: the job takes the
 * cluster-wide {@code quota.reconciliation} lock before doing anything.
 *
 * @since 1.1.0
 */
public class QuotaReconciliationScheduler {

    private static final Logger log = LoggerFactory.getLogger(QuotaReconciliationScheduler.class);

    private final QuotaReconciliationJob job;

    public QuotaReconciliationScheduler(QuotaReconciliationJob job) {
        this.job = job;
    }

    @Scheduled(fixedDelayString = "${holon.tenant.quotas.reconciliation.interval-ms:900000}")
    public void runScheduled() {
        try {
            job.run();
        } catch (RuntimeException e) {
            // Never let a scheduled invocation's exception kill the scheduler thread.
            log.error("Scheduled quota reconciliation failed", e);
        }
    }
}
