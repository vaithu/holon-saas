package com.holonplatform.multitenant.audit.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Spring scheduling trigger for {@link AuditRetentionJob}. Registered only when
 * {@code holon.tenant.audit.retention.enabled=true}; the job itself still requires the
 * cluster-wide {@code JobLock}, so enabling the schedule on every instance is safe.
 *
 * @since 1.1.0
 */
public class AuditRetentionScheduler {

    private static final Logger log = LoggerFactory.getLogger(AuditRetentionScheduler.class);

    private final AuditRetentionJob job;

    public AuditRetentionScheduler(AuditRetentionJob job) {
        this.job = job;
    }

    @Scheduled(fixedDelayString = "${holon.tenant.audit.retention.interval-ms:3600000}")
    public void runScheduled() {
        try {
            job.run();
        } catch (RuntimeException e) {
            // Never let a scheduled invocation's exception kill the scheduler thread.
            log.error("Scheduled audit retention failed", e);
        }
    }
}
