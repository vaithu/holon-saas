package com.holonplatform.multitenant.billing.schedule;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.billing.DunningRecord;
import com.holonplatform.multitenant.billing.dunning.DunningService;
import com.holonplatform.multitenant.job.JobLock;
import com.holonplatform.multitenant.job.JobLock.JobLockHandle;
import com.holonplatform.multitenant.job.JobRun;
import com.holonplatform.multitenant.job.JobRunRecorder;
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
    private final JobRunRecorder recorder;

    public DunningJob(BillingTenantDirectory tenantDirectory, JobLock jobLock,
            DunningService dunningService, Duration lease, TransactionTemplate transactionTemplate) {
        this(tenantDirectory, jobLock, dunningService, lease, transactionTemplate, JobRunRecorder.noop());
    }

    /**
     * @param recorder where a run leaves word of what it advanced; a job that records nothing runs
     *                 exactly as it does without one
     */
    public DunningJob(BillingTenantDirectory tenantDirectory, JobLock jobLock,
            DunningService dunningService, Duration lease, TransactionTemplate transactionTemplate,
            JobRunRecorder recorder) {
        this.recorder = Objects.requireNonNull(recorder, "recorder must not be null");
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
        Instant startedAt = Instant.now();
        Optional<JobLockHandle> acquired;
        try {
            acquired = jobLock.tryAcquire(LOCK_NAME, lease);
        } catch (RuntimeException ex) {
            // The run never started, and an operator still has to see that it was attempted.
            record(JobRun.failed(LOCK_NAME, startedAt, Instant.now(), ex));
            throw ex;
        }
        if (acquired.isEmpty()) {
            log.debug("Dunning job skipped: lock '{}' is held by another instance", LOCK_NAME);
            recordSkipped(startedAt, "the lock is held by another instance");
            return DunningRunReport.notRun();
        }
        try (JobLockHandle handle = acquired.get()) {
            if (!handle.isHeld()) {
                recordSkipped(startedAt, "the lock was not held on acquisition");
                return DunningRunReport.notRun();
            }
            List<TenantDetails> tenants;
            try {
                tenants = TenantContext.callInPlatformScope(tenantDirectory::listTenants);
            } catch (RuntimeException ex) {
                log.error("Dunning job could not list tenants: {}", ex.getMessage(), ex);
                // Nothing was processed because nothing could be looked at: not a clean run.
                record(JobRun.partial(LOCK_NAME, startedAt, Instant.now(), 0L,
                        "the tenant list could not be read"));
                return new DunningRunReport(0, 0, 1, false);
            }
            if (tenants == null) {
                tenants = List.of();
            }
            long scanned = 0;
            long processed = 0;
            long failures = 0;
            boolean stoppedEarly = false;
            for (TenantDetails tenant : tenants) {
                if (!handle.isHeld()) {
                    log.warn("Dunning lock '{}' was lost mid-run; stopping after {} tenant(s)",
                            LOCK_NAME, scanned);
                    stoppedEarly = true;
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
            // A run that stopped early, or lost tenants to failures, did not do what it was asked
            // to do: that is a partial run, never a clean one.
            boolean clean = failures == 0 && !stoppedEarly;
            String detail = "processed " + processed + " dunning case(s) across " + scanned + " tenant(s)"
                    + (stoppedEarly ? "; the lock was lost and the run stopped early" : "")
                    + (failures == 0 ? "" : "; " + failures + " tenant(s) failed");
            record(clean
                    ? JobRun.success(LOCK_NAME, startedAt, Instant.now(), processed, detail)
                    : JobRun.partial(LOCK_NAME, startedAt, Instant.now(), processed, detail));
            return new DunningRunReport(scanned, processed, failures, false);
        } catch (RuntimeException ex) {
            record(JobRun.failed(LOCK_NAME, startedAt, Instant.now(), ex));
            throw ex;
        }
    }

    // Recording must never break a run: a run that cannot even be described (or a recorder that
    // misbehaves) is logged, never thrown at the job that has already finished its work.
    private void record(JobRun run) {
        try {
            recorder.record(run);
        } catch (RuntimeException e) {
            log.warn("Could not record the '{}' run", LOCK_NAME, e);
        }
    }

    private void recordSkipped(Instant at, String reason) {
        try {
            recorder.recordSkipped(LOCK_NAME, at, reason);
        } catch (RuntimeException e) {
            log.warn("Could not record that '{}' was skipped", LOCK_NAME, e);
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
