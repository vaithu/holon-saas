package com.holonplatform.multitenant.quotas.internal;

import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.job.JobLock;
import com.holonplatform.multitenant.job.JobLock.JobLockHandle;
import com.holonplatform.multitenant.job.JobRun;
import com.holonplatform.multitenant.job.JobRunRecorder;
import com.holonplatform.multitenant.quotas.QuotaDefinition;
import com.holonplatform.multitenant.quotas.QuotaUsageCounterStore;
import com.holonplatform.multitenant.quotas.QuotaUsageProvider;
import com.holonplatform.multitenant.quotas.TenantQuotaService;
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
 * Repairs drift between the shared quota usage counters and the authoritative usage reported by
 * the {@link QuotaUsageProvider}s.
 *
 * <h2>Why drift exists</h2>
 * <p>The counters in {@code tenant_quota_usage} are an <em>admission ledger</em>: they count what
 * was reserved, which is what makes admission atomic across instances. They can therefore differ
 * from the truth in both directions — an instance that crashed between reserving and releasing
 * leaks a unit, and a row deleted outside the quota service was never decremented. Neither is a
 * correctness problem for the ledger (it errs conservative or is repaired here); both are exactly
 * what this job fixes.
 *
 * <h2>Safe to run on every instance</h2>
 * <p>Like every framework job it takes a {@link JobLock} ({@value #LOCK_NAME}) first, so two
 * instances never reconcile the same tenant at once — a lost race between a reconciliation reset
 * and a concurrent reservation is harmless (the reset is absolute), but running the full sweep
 * once is the point of the lock.
 *
 * <h2>Which keys are reconciled</h2>
 * <p>Only keys with a registered {@link QuotaUsageProvider}: those are the keys for which a number
 * other than the ledger exists. A key with no provider has no authoritative count, so resetting it
 * to zero would wipe legitimate reservations — it is left alone (and logged once per key).
 *
 * <h2>Failure isolation</h2>
 * <p>A failure in one tenant or one key is logged and does not abort the rest of the sweep; the
 * lock is released through try-with-resources.
 *
 * @since 1.1.0
 */
public class QuotaReconciliationJob {

    private static final Logger log = LoggerFactory.getLogger(QuotaReconciliationJob.class);

    /** Globally unique lock name for this job. */
    public static final String LOCK_NAME = "quota.reconciliation";

    /** Default lock lease — must exceed the worst-case sweep. */
    public static final Duration DEFAULT_LEASE = Duration.ofMinutes(10);

    private final JobLock jobLock;
    private final TenantQuotaService quotaService;
    private final List<QuotaUsageProvider> usageProviders;
    private final QuotaUsageCounterStore counterStore;
    private final Supplier<List<TenantDetails>> tenantSupplier;
    private final Duration lease;
    private final Clock clock;
    private final JobRunRecorder recorder;

    public QuotaReconciliationJob(JobLock jobLock,
                                  TenantQuotaService quotaService,
                                  List<QuotaUsageProvider> usageProviders,
                                  QuotaUsageCounterStore counterStore,
                                  Supplier<List<TenantDetails>> tenantSupplier) {
        this(jobLock, quotaService, usageProviders, counterStore, tenantSupplier,
                DEFAULT_LEASE, Clock.systemUTC());
    }

    public QuotaReconciliationJob(JobLock jobLock,
                                  TenantQuotaService quotaService,
                                  List<QuotaUsageProvider> usageProviders,
                                  QuotaUsageCounterStore counterStore,
                                  Supplier<List<TenantDetails>> tenantSupplier,
                                  Duration lease,
                                  Clock clock) {
        this(jobLock, quotaService, usageProviders, counterStore, tenantSupplier, lease, clock,
                JobRunRecorder.noop());
    }

    /**
     * @param recorder where a pass leaves word of what it did; a job that records nothing runs
     *                 exactly as it does without one
     */
    public QuotaReconciliationJob(JobLock jobLock,
                                  TenantQuotaService quotaService,
                                  List<QuotaUsageProvider> usageProviders,
                                  QuotaUsageCounterStore counterStore,
                                  Supplier<List<TenantDetails>> tenantSupplier,
                                  Duration lease,
                                  Clock clock,
                                  JobRunRecorder recorder) {
        this.jobLock = Objects.requireNonNull(jobLock, "jobLock must not be null");
        this.quotaService = Objects.requireNonNull(quotaService, "quotaService must not be null");
        this.usageProviders = usageProviders != null ? List.copyOf(usageProviders) : List.of();
        this.counterStore = Objects.requireNonNull(counterStore, "counterStore must not be null");
        this.tenantSupplier = Objects.requireNonNull(tenantSupplier, "tenantSupplier must not be null");
        this.lease = Objects.requireNonNull(lease, "lease must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.recorder = Objects.requireNonNull(recorder, "recorder must not be null");
    }

    /**
     * Runs one reconciliation pass if this instance wins the lock.
     *
     * @return the number of counters that were corrected
     */
    public long run() {
        Instant startedAt = clock.instant();
        Optional<JobLockHandle> acquired;
        try {
            acquired = jobLock.tryAcquire(LOCK_NAME, lease);
        } catch (RuntimeException e) {
            // The sweep never started, and an operator still has to see that it was attempted.
            record(JobRun.failed(LOCK_NAME, startedAt, clock.instant(), e));
            throw e;
        }
        if (acquired.isEmpty()) {
            log.debug("Quota reconciliation skipped — '{}' is held by another instance", LOCK_NAME);
            recordSkipped(startedAt, "the lock is held by another instance");
            return 0L;
        }
        try (JobLockHandle handle = acquired.get()) {
            List<QuotaDefinition> definitions = quotaService.listDefinitions();
            TenantList tenants = tenants();
            long repaired = 0L;
            long failed = 0L;
            boolean stoppedEarly = false;
            for (TenantDetails tenant : tenants.tenants()) {
                try {
                    TenantSweep sweep = TenantContextTemplate.call(tenant,
                            () -> reconcileTenant(tenant.tenantId(), definitions));
                    repaired += sweep.repaired();
                    failed += sweep.failed();
                } catch (RuntimeException e) {
                    failed++;
                    log.error("Quota reconciliation failed for tenant '{}' — continuing with the rest",
                            tenant.tenantId(), e);
                }
                // A sweep that outlives its lease may have been taken over: stop issuing writes
                // rather than racing the instance that now owns the lock.
                if (!handle.isHeld()) {
                    log.warn("Quota reconciliation lost lock '{}' (lease expired) — stopping this pass",
                            LOCK_NAME);
                    stoppedEarly = true;
                    break;
                }
            }
            log.info("Quota reconciliation corrected {} counters", repaired);
            // A sweep that stopped early, or could not read the tenant list, did not do what it was
            // asked to do: that is a partial sweep, never a clean one.
            boolean clean = failed == 0 && tenants.enumerated() && !stoppedEarly;
            String detail = "corrected " + repaired + " counter(s) across " + tenants.tenants().size()
                    + " tenant(s)"
                    + (tenants.enumerated() ? "" : "; the tenant list could not be read")
                    + (stoppedEarly ? "; the lease was lost and the sweep stopped early" : "")
                    + (failed == 0 ? "" : "; " + failed + " unit(s) failed");
            record(clean
                    ? JobRun.success(LOCK_NAME, startedAt, clock.instant(), repaired, detail)
                    : JobRun.partial(LOCK_NAME, startedAt, clock.instant(), repaired, detail));
            return repaired;
        } catch (RuntimeException e) {
            record(JobRun.failed(LOCK_NAME, startedAt, clock.instant(), e));
            throw e;
        }
    }

    private TenantSweep reconcileTenant(String tenantId, List<QuotaDefinition> definitions) {
        long repaired = 0L;
        long failed = 0L;
        for (QuotaDefinition definition : definitions) {
            QuotaUsageProvider provider = providerFor(definition);
            if (provider == null) {
                continue;
            }
            try {
                long actual = Math.max(0L, provider.getCurrentUsage(tenantId, definition.key()));
                long stored = counterStore.currentUsage(tenantId, definition.key().key());
                if (stored != actual) {
                    counterStore.resetUsage(tenantId, definition.key().key(), actual);
                    quotaService.invalidateUsageCache(tenantId, definition.key());
                    repaired++;
                    log.info("Reconciled quota '{}' for tenant '{}': {} -> {}",
                            definition.key().key(), tenantId, stored, actual);
                }
            } catch (RuntimeException e) {
                failed++;
                log.error("Could not reconcile quota '{}' for tenant '{}': {}",
                        definition.key().key(), tenantId, e.getMessage(), e);
            }
        }
        return new TenantSweep(repaired, failed);
    }

    private QuotaUsageProvider providerFor(QuotaDefinition definition) {
        for (QuotaUsageProvider provider : usageProviders) {
            if (provider.supports(definition.key())) {
                return provider;
            }
        }
        return null;
    }

    private TenantList tenants() {
        try {
            List<TenantDetails> found = tenantSupplier.get();
            return new TenantList(found != null ? found : List.of(), true);
        } catch (RuntimeException e) {
            log.error("Could not enumerate tenants for quota reconciliation — skipping this pass", e);
            return new TenantList(List.of(), false);
        }
    }

    // Recording must never break a sweep: a run that cannot even be described (or a recorder that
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

    /** What one tenant's sweep corrected, and how many of its keys could not be reconciled. */
    private record TenantSweep(long repaired, long failed) {
    }

    /**
     * The tenants of one pass and whether they could be read at all — an empty list that could not
     * be read means something different from an empty list that was read.
     */
    private record TenantList(List<TenantDetails> tenants, boolean enumerated) {
    }
}
