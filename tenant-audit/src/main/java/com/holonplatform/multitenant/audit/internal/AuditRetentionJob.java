package com.holonplatform.multitenant.audit.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.audit.AuditRetentionService;
import com.holonplatform.multitenant.job.JobLock;
import com.holonplatform.multitenant.job.JobLock.JobLockHandle;
import com.holonplatform.multitenant.job.JobRun;
import com.holonplatform.multitenant.job.JobRunRecorder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Cluster-safe audit retention: obtains the {@link JobLock} named {@value #LOCK_NAME}, then
 * purges entries older than the configured period in each tenant schema.
 *
 * <h2>Why per-tenant binding</h2>
 * <p>Audit entries live in each tenant's schema, and the router picks the schema from
 * {@link TenantContext}. The job therefore binds each {@link TenantDetails} through
 * {@link TenantContextTemplate} around its purge call — the transaction inside
 * {@link AuditRetentionService} starts after the binding, so it acquires a connection on the
 * right tenant schema. The tenant list itself is platform data and is supplied by the
 * auto-configuration inside a platform scope.
 *
 * <h2>Failure isolation</h2>
 * <p>A failure in one tenant is logged and does not abort the remaining tenants; the lock is
 * always released via try-with-resources.
 *
 * @since 1.1.0
 */
public class AuditRetentionJob {

    private static final Logger log = LoggerFactory.getLogger(AuditRetentionJob.class);

    /** Globally unique lock name for this job. */
    public static final String LOCK_NAME = "audit.retention";

    /** Default lock lease — must exceed the worst-case run of the job. */
    public static final Duration DEFAULT_LEASE = Duration.ofMinutes(10);

    private final JobLock jobLock;
    private final AuditRetentionService retentionService;
    private final Supplier<List<TenantDetails>> tenantSupplier;
    private final Duration retentionPeriod;
    private final Duration lease;
    private final Clock clock;
    private final JobRunRecorder recorder;

    public AuditRetentionJob(JobLock jobLock,
                             AuditRetentionService retentionService,
                             Supplier<List<TenantDetails>> tenantSupplier,
                             Duration retentionPeriod) {
        this(jobLock, retentionService, tenantSupplier, retentionPeriod, DEFAULT_LEASE, Clock.systemUTC());
    }

    public AuditRetentionJob(JobLock jobLock,
                             AuditRetentionService retentionService,
                             Supplier<List<TenantDetails>> tenantSupplier,
                             Duration retentionPeriod,
                             Duration lease,
                             Clock clock) {
        this(jobLock, retentionService, tenantSupplier, retentionPeriod, lease, clock, JobRunRecorder.noop());
    }

    /**
     * @param recorder where a pass leaves word of what it purged; a job that records nothing runs
     *                 exactly as it does without one
     */
    public AuditRetentionJob(JobLock jobLock,
                             AuditRetentionService retentionService,
                             Supplier<List<TenantDetails>> tenantSupplier,
                             Duration retentionPeriod,
                             Duration lease,
                             Clock clock,
                             JobRunRecorder recorder) {
        this.jobLock = Objects.requireNonNull(jobLock, "jobLock must not be null");
        this.retentionService = Objects.requireNonNull(retentionService, "retentionService must not be null");
        this.tenantSupplier = Objects.requireNonNull(tenantSupplier, "tenantSupplier must not be null");
        this.retentionPeriod = Objects.requireNonNull(retentionPeriod, "retentionPeriod must not be null");
        this.lease = Objects.requireNonNull(lease, "lease must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.recorder = Objects.requireNonNull(recorder, "recorder must not be null");
        if (retentionPeriod.isZero() || retentionPeriod.isNegative()) {
            throw new IllegalArgumentException("retentionPeriod must be positive");
        }
    }

    /**
     * Runs one retention pass if this instance wins the lock.
     *
     * @return the number of entries purged across all tenants
     */
    public long run() {
        Instant startedAt = clock.instant();
        Optional<JobLockHandle> acquired;
        try {
            acquired = jobLock.tryAcquire(LOCK_NAME, lease);
        } catch (RuntimeException e) {
            // The pass never started, and an operator still has to see that it was attempted.
            record(JobRun.failed(LOCK_NAME, startedAt, clock.instant(), e));
            throw e;
        }
        if (acquired.isEmpty()) {
            log.debug("Audit retention skipped — '{}' is held by another instance", LOCK_NAME);
            recordSkipped(startedAt, "the lock is held by another instance");
            return 0L;
        }
        try (JobLockHandle handle = acquired.get()) {
            Instant cutoff = clock.instant().minus(retentionPeriod);
            TenantList tenants = tenants();
            long total = 0L;
            long failed = 0L;
            for (TenantDetails tenant : tenants.tenants()) {
                try {
                    long deleted = TenantContextTemplate.call(tenant,
                            () -> retentionService.purgeOlderThan(tenant.tenantId(), cutoff));
                    total += deleted;
                } catch (RuntimeException e) {
                    failed++;
                    log.error("Audit retention failed for tenant '{}' — continuing with the rest",
                            tenant.tenantId(), e);
                }
            }
            log.info("Audit retention pass purged {} entries older than {} (lease held: {})",
                    total, cutoff, handle.isHeld());
            // A pass that could not read the tenant list purged nothing because it could not look,
            // not because there was nothing to purge: that is a partial pass, never a clean one.
            boolean clean = failed == 0 && tenants.enumerated();
            String detail = "purged " + total + " entries older than " + cutoff
                    + (tenants.enumerated() ? "" : "; the tenant list could not be read")
                    + (failed == 0 ? "" : "; " + failed + " tenant(s) failed");
            record(clean
                    ? JobRun.success(LOCK_NAME, startedAt, clock.instant(), total, detail)
                    : JobRun.partial(LOCK_NAME, startedAt, clock.instant(), total, detail));
            return total;
        } catch (RuntimeException e) {
            // The pass itself failed, so nothing it purged can be relied on. The run is recorded as
            // failed and the exception still reaches the scheduler that logged it before.
            record(JobRun.failed(LOCK_NAME, startedAt, clock.instant(), e));
            throw e;
        }
    }

    private TenantList tenants() {
        try {
            List<TenantDetails> found = tenantSupplier.get();
            return new TenantList(found != null ? found : List.of(), true);
        } catch (RuntimeException e) {
            log.error("Could not enumerate tenants for audit retention — skipping this pass", e);
            return new TenantList(List.of(), false);
        }
    }

    // Recording must never break a pass: a run that cannot even be described (or a recorder that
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

    /**
     * The tenants of one pass and whether they could be read at all — an empty list that could not
     * be read means something different from an empty list that was read.
     */
    private record TenantList(List<TenantDetails> tenants, boolean enumerated) {
    }
}
