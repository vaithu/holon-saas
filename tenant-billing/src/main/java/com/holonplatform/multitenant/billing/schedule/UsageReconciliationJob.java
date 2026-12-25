package com.holonplatform.multitenant.billing.schedule;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.billing.Subscription;
import com.holonplatform.multitenant.billing.TenantBillingException;
import com.holonplatform.multitenant.billing.TenantBillingService;
import com.holonplatform.multitenant.billing.UsageRecord;
import com.holonplatform.multitenant.billing.internal.InvoiceDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.UsageRecordDatastoreHelper;
import com.holonplatform.multitenant.billing.metering.UsageInvoiceService;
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
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Reconciles metered usage with invoices.
 *
 * <h2>Two jobs in one run</h2>
 * <ol>
 *   <li><b>Catch-up invoicing.</b> For each tenant, issues the usage invoice for a closed window
 *       — the subscription's ended billing period when there is one, otherwise the previous
 *       complete UTC calendar month. {@link UsageInvoiceService#issueInvoice} is idempotent per
 *       window (the invoice {@code externalRef} encodes the window), so re-running is safe.</li>
 *   <li><b>Orphan repair.</b> Finds usage records marked INVOICED whose {@code invoiceId} no
 *       longer exists in the invoice table and resets them to RECORDED so they are billed again,
 *       rather than being silently lost. The reset is guarded on the INVOICED status so a
 *       concurrent re-invoice is not clobbered.</li>
 * </ol>
 *
 * <p>Guarded by {@link JobLock} (lock name {@code billing.usage.reconciliation}). Scheduling is
 * disabled with {@code holon.tenant.billing.scheduling.enabled=false}.
 */
public class UsageReconciliationJob {

    private static final Logger log = LoggerFactory.getLogger(UsageReconciliationJob.class);

    public static final String LOCK_NAME = "billing.usage.reconciliation";

    private static final int PAGE_SIZE = 500;

    private final BillingTenantDirectory tenantDirectory;
    private final JobLock jobLock;
    private final TenantBillingService billingService;
    private final UsageInvoiceService usageInvoiceService;
    private final UsageRecordDatastoreHelper usageHelper;
    private final InvoiceDatastoreHelper invoiceHelper;
    private final Duration lease;
    private final TransactionTemplate transactionTemplate;
    private final JobRunRecorder recorder;

    public UsageReconciliationJob(BillingTenantDirectory tenantDirectory, JobLock jobLock,
            TenantBillingService billingService, UsageInvoiceService usageInvoiceService,
            UsageRecordDatastoreHelper usageHelper, InvoiceDatastoreHelper invoiceHelper,
            Duration lease, TransactionTemplate transactionTemplate) {
        this(tenantDirectory, jobLock, billingService, usageInvoiceService, usageHelper, invoiceHelper,
                lease, transactionTemplate, JobRunRecorder.noop());
    }

    /**
     * @param recorder where a run leaves word of the invoices it issued and the orphans it reset; a
     *                 job that records nothing runs exactly as it does without one
     */
    public UsageReconciliationJob(BillingTenantDirectory tenantDirectory, JobLock jobLock,
            TenantBillingService billingService, UsageInvoiceService usageInvoiceService,
            UsageRecordDatastoreHelper usageHelper, InvoiceDatastoreHelper invoiceHelper,
            Duration lease, TransactionTemplate transactionTemplate, JobRunRecorder recorder) {
        this.recorder = Objects.requireNonNull(recorder, "recorder must not be null");
        this.tenantDirectory = Objects.requireNonNull(tenantDirectory, "tenantDirectory must not be null");
        this.jobLock = Objects.requireNonNull(jobLock, "jobLock must not be null");
        this.billingService = Objects.requireNonNull(billingService, "billingService must not be null");
        this.usageInvoiceService = Objects.requireNonNull(usageInvoiceService,
                "usageInvoiceService must not be null");
        this.usageHelper = Objects.requireNonNull(usageHelper, "usageHelper must not be null");
        this.invoiceHelper = Objects.requireNonNull(invoiceHelper, "invoiceHelper must not be null");
        this.lease = Objects.requireNonNull(lease, "lease must not be null");
        if (lease.isZero() || lease.isNegative()) {
            throw new IllegalArgumentException("lease must be positive");
        }
        this.transactionTemplate = transactionTemplate;
        if (!jobLock.isDistributed()) {
            log.warn("UsageReconciliationJob is using a non-distributed JobLock ({}). In a multi-instance "
                    + "deployment configure a distributed JobLock.", jobLock.getClass().getSimpleName());
        }
    }

    /** Scheduled entry point; delegates to the lock-guarded {@link #run()}. */
    @Scheduled(fixedDelayString = "${holon.tenant.billing.usage.reconciliation.interval-ms:3600000}",
            initialDelayString = "${holon.tenant.billing.usage.reconciliation.initial-delay-ms:120000}")
    public void scheduledRun() {
        try {
            run();
        } catch (RuntimeException ex) {
            log.error("Scheduled usage reconciliation failed: {}", ex.getMessage(), ex);
        }
    }

    public UsageReconciliationReport run() {
        return run(Instant.now());
    }

    public UsageReconciliationReport run(Instant now) {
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
            log.debug("Usage reconciliation skipped: lock '{}' is held by another instance", LOCK_NAME);
            recordSkipped(startedAt, "the lock is held by another instance");
            return UsageReconciliationReport.notRun();
        }
        try (JobLockHandle handle = acquired.get()) {
            if (!handle.isHeld()) {
                recordSkipped(startedAt, "the lock was not held on acquisition");
                return UsageReconciliationReport.notRun();
            }
            List<TenantDetails> tenants;
            try {
                tenants = TenantContext.callInPlatformScope(tenantDirectory::listTenants);
            } catch (RuntimeException ex) {
                log.error("Usage reconciliation could not list tenants: {}", ex.getMessage(), ex);
                // Nothing was reconciled because nothing could be looked at: not a clean run.
                record(JobRun.partial(LOCK_NAME, startedAt, Instant.now(), 0L,
                        "the tenant list could not be read"));
                return new UsageReconciliationReport(0, 0, 0, 1, false);
            }
            if (tenants == null) {
                tenants = List.of();
            }
            long scanned = 0;
            long invoicesIssued = 0;
            long orphansReset = 0;
            long failures = 0;
            boolean stoppedEarly = false;
            for (TenantDetails tenant : tenants) {
                if (!handle.isHeld()) {
                    log.warn("Usage reconciliation lock '{}' was lost mid-run; stopping after {} tenant(s)",
                            LOCK_NAME, scanned);
                    stoppedEarly = true;
                    break;
                }
                scanned++;
                try {
                    // The scheduled reconciliation has no authenticated principal, while issuing
                    // the usage invoice it drives (issueInvoice → saveInvoice, invoice numbering)
                    // is @RequiresPermission-guarded. Each tenant's work enters an explicit
                    // system permission scope that exits with its transaction.
                    TenantResult result = TenantContextTemplate.call(tenant,
                            () -> SystemPermissionContext.callAsSystem(
                                    () -> inTransaction(() -> reconcileTenant(tenant.tenantId(), now))));
                    if (result.invoiceIssued()) {
                        invoicesIssued++;
                    }
                    orphansReset += result.orphanedReset();
                } catch (RuntimeException ex) {
                    failures++;
                    log.error("Usage reconciliation failed for tenant '{}': {}", tenant.tenantId(),
                            ex.getMessage(), ex);
                }
            }
            if (invoicesIssued > 0 || orphansReset > 0 || failures > 0) {
                log.info("Usage reconciliation run: scanned={}, invoicesIssued={}, orphansReset={}, failures={}",
                        scanned, invoicesIssued, orphansReset, failures);
            }
            // A run that stopped early, or lost tenants to failures, did not do what it was asked
            // to do: that is a partial run, never a clean one.
            long items = invoicesIssued + orphansReset;
            boolean clean = failures == 0 && !stoppedEarly;
            String detail = "issued " + invoicesIssued + " invoice(s) and reset " + orphansReset
                    + " orphaned usage record(s) across " + scanned + " tenant(s)"
                    + (stoppedEarly ? "; the lock was lost and the run stopped early" : "")
                    + (failures == 0 ? "" : "; " + failures + " tenant(s) failed");
            record(clean
                    ? JobRun.success(LOCK_NAME, startedAt, Instant.now(), items, detail)
                    : JobRun.partial(LOCK_NAME, startedAt, Instant.now(), items, detail));
            return new UsageReconciliationReport(scanned, invoicesIssued, orphansReset, failures, false);
        } catch (RuntimeException ex) {
            record(JobRun.failed(LOCK_NAME, startedAt, Instant.now(), ex));
            throw ex;
        }
    }

    private TenantResult reconcileTenant(String tenantId, Instant now) {
        Instant windowStart;
        Instant windowEnd;
        Subscription subscription = billingService.findByTenant(tenantId).orElse(null);
        if (subscription != null && subscription.periodStart() != null && subscription.periodEnd() != null
                && !subscription.periodEnd().isAfter(now)) {
            windowStart = subscription.periodStart();
            windowEnd = subscription.periodEnd();
        } else {
            YearMonth currentMonth = YearMonth.from(now.atZone(ZoneOffset.UTC));
            YearMonth previousMonth = currentMonth.minusMonths(1);
            windowStart = previousMonth.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
            windowEnd = currentMonth.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        }

        boolean invoiceIssued;
        try {
            invoiceIssued = usageInvoiceService.issueInvoice(tenantId, windowStart, windowEnd).isPresent();
        } catch (TenantBillingException ex) {
            // A missing price is a configuration problem that must not silently drop usage; let
            // the tenant-level failure be counted and retried after configuration is fixed.
            throw ex;
        }

        List<String> orphanUsageIds = new ArrayList<>();
        int offset = 0;
        while (true) {
            List<UsageRecord> page = usageHelper.findInvoiced(tenantId, offset, PAGE_SIZE);
            if (page.isEmpty()) {
                break;
            }
            for (UsageRecord record : page) {
                String invoiceId = record.invoiceId();
                if (invoiceId == null || invoiceId.isBlank() || invoiceHelper.findById(invoiceId).isEmpty()) {
                    orphanUsageIds.add(record.usageId());
                }
            }
            offset += page.size();
            if (page.size() < PAGE_SIZE) {
                break;
            }
        }
        long reset = 0;
        for (String usageId : orphanUsageIds) {
            reset += usageHelper.resetToRecorded(tenantId, usageId);
        }
        if (!orphanUsageIds.isEmpty()) {
            log.warn("Reset {} orphaned INVOICED usage record(s) to RECORDED for tenant '{}'",
                    reset, tenantId);
        }
        return new TenantResult(invoiceIssued, reset);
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

    private record TenantResult(boolean invoiceIssued, long orphanedReset) {
    }

    /**
     * Summary of one reconciliation run.
     *
     * @param scannedTenants       tenants examined
     * @param invoicesIssued       catch-up invoices created
     * @param orphanedRecordsReset usage records reset from INVOICED to RECORDED
     * @param failures             tenants whose processing threw
     * @param skipped              true when the job lock was not acquired / held
     */
    public record UsageReconciliationReport(long scannedTenants, long invoicesIssued,
            long orphanedRecordsReset, long failures, boolean skipped) {

        // Named notRun(), not skipped(): a static method with the same name as a record
        // component accessor is rejected by javac as an invalid accessor.
        static UsageReconciliationReport notRun() {
            return new UsageReconciliationReport(0, 0, 0, 0, true);
        }
    }
}
