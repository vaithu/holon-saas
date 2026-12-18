package com.holonplatform.multitenant.billing.schedule;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.billing.DunningRecord;
import com.holonplatform.multitenant.billing.dunning.DunningService;
import com.holonplatform.multitenant.job.JobLock;
import com.holonplatform.multitenant.job.JobLock.JobLockHandle;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Advances due dunning cases for every tenant: performs scheduled payment retries and suspends
 * tenants whose grace period has expired.
 *
 * <p>Guarded by {@link JobLock} (lock name {@code billing.dunning}). Delegates to
 * {@link DunningService#processDueForTenant(String, Instant)} per tenant inside a transaction
 * begun after the tenant is bound. Scheduling is disabled with
 * {@code holon.tenant.billing.scheduling.enabled=false}.
 */
public class DunningJob {

    private static final Logger log = LoggerFactory.getLogger(DunningJob.class);

    public static final String LOCK_NAME = "billing.dunning";

    private final BillingTenantDirectory tenantDirectory;
    private final JobLock jobLock;
    private final DunningService dunningService;
    private final Duration lease;
    private final TransactionTemplate transactionTemplate;

    public DunningJob(BillingTenantDirectory tenantDirectory, JobLock jobLock,
            DunningService dunningService, Duration lease, TransactionTemplate transactionTemplate) {
        this.tenantDirectory = Objects.requireNonNull(tenantDirectory, "tenantDirectory must not be null");
        this.jobLock = Objects.requireNonNull(jobLock, "jobLock must not be null");
        this.dunningService = Objects.requireNonNull(dunningService, "dunningService must not be null");
        this.lease = Objects.requireNonNull(lease, "lease must not be null");
        if (lease.isZero() || lease.isNegative()) {
            throw new IllegalArgumentException("lease must be positive");
        }
        this.transactionTemplate = transactionTemplate;
        if (!jobLock.isDistributed()) {
            log.warn("DunningJob is using a non-distributed JobLock ({}). In a multi-instance "
                    + "deployment configure a distributed JobLock.", jobLock.getClass().getSimpleName());
        }
    }

    /** Scheduled entry point; delegates to the lock-guarded {@link #run()}. */
    @Scheduled(fixedDelayString = "${holon.tenant.billing.dunning.interval-ms:900000}",
            initialDelayString = "${holon.tenant.billing.dunning.initial-delay-ms:60000}")
    public void scheduledRun() {
        try {
            run();
        } catch (RuntimeException ex) {
            log.error("Scheduled dunning run failed: {}", ex.getMessage(), ex);
        }
    }

    public DunningRunReport run() {
        return run(Instant.now());
    }

    public DunningRunReport run(Instant now) {
        Objects.requireNonNull(now, "now must not be null");
        Optional<JobLockHandle> acquired = jobLock.tryAcquire(LOCK_NAME, lease);
        if (acquired.isEmpty()) {
            log.debug("Dunning job skipped: lock '{}' is held by another instance", LOCK_NAME);
            return DunningRunReport.notRun();
        }
        try (JobLockHandle handle = acquired.get()) {
            if (!handle.isHeld()) {
                return DunningRunReport.notRun();
            }
            List<TenantDetails> tenants;
            try {
                tenants = TenantContext.callInPlatformScope(tenantDirectory::listTenants);
            } catch (RuntimeException ex) {
                log.error("Dunning job could not list tenants: {}", ex.getMessage(), ex);
                return new DunningRunReport(0, 0, 1, false);
            }
            if (tenants == null) {
                tenants = List.of();
            }
            long scanned = 0;
            long processed = 0;
            long failures = 0;
            for (TenantDetails tenant : tenants) {
                if (!handle.isHeld()) {
                    log.warn("Dunning lock '{}' was lost mid-run; stopping after {} tenant(s)",
                            LOCK_NAME, scanned);
                    break;
                }
                scanned++;
                try {
                    // The scheduled dunning run has no human principal; processDueForTenant (and
                    // the billing/dunning writes it drives: retry charge, markPastDue, expire,
                    // reactivate) is @RequiresPermission-guarded, so each tenant's work enters an
                    // explicit system permission scope that exits with its transaction.
                    List<DunningRecord> changed = TenantContextTemplate.call(tenant,
                            () -> SystemPermissionContext.callAsSystem(
                                    () -> inTransaction(() -> dunningService.processDueForTenant(tenant.tenantId(), now))));
                    processed += changed.size();
                } catch (RuntimeException ex) {
                    failures++;
                    log.error("Dunning processing failed for tenant '{}': {}", tenant.tenantId(),
                            ex.getMessage(), ex);
                }
            }
            if (processed > 0 || failures > 0) {
                log.info("Dunning run: scanned={}, processedCases={}, failures={}", scanned, processed, failures);
            }
            return new DunningRunReport(scanned, processed, failures, false);
        }
    }

    private <T> T inTransaction(Supplier<T> action) {
        if (transactionTemplate == null) {
            return action.get();
        }
        return transactionTemplate.execute(status -> action.get());
    }

    /**
     * Summary of one dunning run.
     *
     * @param scannedTenants tenants examined
     * @param processedCases dunning cases changed (retried or suspended)
     * @param failures       tenants whose processing threw
     * @param skipped        true when the job lock was not acquired / held
     */
    public record DunningRunReport(long scannedTenants, long processedCases, long failures, boolean skipped) {

        // Named notRun(), not skipped(): a static method with the same name as a record
        // component accessor is rejected by javac as an invalid accessor.
        static DunningRunReport notRun() {
            return new DunningRunReport(0, 0, 0, true);
        }
    }
}
