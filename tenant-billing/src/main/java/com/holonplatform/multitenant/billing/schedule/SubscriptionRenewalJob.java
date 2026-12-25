package com.holonplatform.multitenant.billing.schedule;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.billing.Invoice;
import com.holonplatform.multitenant.billing.InvoiceStatus;
import com.holonplatform.multitenant.billing.Subscription;
import com.holonplatform.multitenant.billing.TenantBillingService;
import com.holonplatform.multitenant.billing.dunning.DunningService;
import com.holonplatform.multitenant.billing.invoicing.InvoiceNumberGenerator;
import com.holonplatform.multitenant.billing.internal.InvoiceDatastoreHelper;
import com.holonplatform.multitenant.billing.payment.PaymentAttemptResult;
import com.holonplatform.multitenant.billing.payment.PaymentCollectionService;
import com.holonplatform.multitenant.billing.pricing.PlanPrice;
import com.holonplatform.multitenant.billing.pricing.PlanPriceProvider;
import com.holonplatform.multitenant.billing.tax.TaxAmount;
import com.holonplatform.multitenant.billing.tax.TaxCalculator;
import com.holonplatform.multitenant.billing.tax.TaxRule;
import com.holonplatform.multitenant.job.JobLock;
import com.holonplatform.multitenant.job.JobLock.JobLockHandle;
import com.holonplatform.multitenant.job.JobRun;
import com.holonplatform.multitenant.job.JobRunRecorder;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Renews or expires subscriptions whose period has ended.
 *
 * <h2>Never keeps an unpaid tenant on a paid plan</h2>
 * <p>Renewal only moves the billing period forward after the new period is paid (a paid invoice
 * exists or a charge succeeds). Otherwise the job raises the renewal invoice (idempotently,
 * keyed by {@code renewal:<tenant>:<periodEnd>}), attempts to collect it when payment is
 * configured, and hands any failure to {@link DunningService} — which marks the subscription
 * {@code PAST_DUE} and eventually suspends it. A plan with no configured price is never treated
 * as free: the job logs an error and starts dunning with no invoice, so the case still reaches
 * suspension.
 *
 * <p>A {@code CANCELLED} subscription is expired once its paid period ends, which is the
 * "expires subscriptions" half of the job.
 *
 * <h2>Locking</h2>
 * <p>Every run first acquires {@link JobLock} (lock name {@code billing.renewals}). A multi
 * instance deployment must configure a distributed {@link JobLock}; the default
 * {@code NoOpJobLock} only prevents double execution inside one JVM. If the lock cannot be
 * acquired (or is lost mid-run) the job does nothing rather than risk double invoicing.
 *
 * <h2>Scheduling</h2>
 * <p>{@link #scheduledRun()} is the {@code @Scheduled} entry point and merely delegates to
 * {@link #run()} — the lock is acquired inside {@code run}, so there is no bare scheduled
 * method that can run unlocked. Disable scheduling globally with
 * {@code holon.tenant.billing.scheduling.enabled=false}.
 */
public class SubscriptionRenewalJob {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionRenewalJob.class);

    public static final String LOCK_NAME = "billing.renewals";

    private final BillingTenantDirectory tenantDirectory;
    private final JobLock jobLock;
    private final TenantBillingService billingService;
    private final DunningService dunningService;
    /** Null when no payment collection is configured — renewal invoices stay open and dunning. */
    private final PaymentCollectionService paymentCollectionService;
    /** Null when no pricing is configured — renewals fail closed into dunning. */
    private final PlanPriceProvider planPriceProvider;
    private final InvoiceNumberGenerator invoiceNumberGenerator;
    private final InvoiceDatastoreHelper invoiceHelper;
    private final TaxCalculator taxCalculator;
    /** Null means no tax configured (the application opted out). */
    private final TaxRule taxRule;
    private final RoundingMode roundingMode;
    private final Duration renewalPeriod;
    private final Duration lease;
    private final TransactionTemplate transactionTemplate;
    private final JobRunRecorder recorder;

    public SubscriptionRenewalJob(BillingTenantDirectory tenantDirectory, JobLock jobLock,
            TenantBillingService billingService, DunningService dunningService,
            PaymentCollectionService paymentCollectionService, PlanPriceProvider planPriceProvider,
            InvoiceNumberGenerator invoiceNumberGenerator, InvoiceDatastoreHelper invoiceHelper,
            TaxCalculator taxCalculator, TaxRule taxRule, RoundingMode roundingMode,
            Duration renewalPeriod, Duration lease, TransactionTemplate transactionTemplate) {
        this(tenantDirectory, jobLock, billingService, dunningService, paymentCollectionService,
                planPriceProvider, invoiceNumberGenerator, invoiceHelper, taxCalculator, taxRule,
                roundingMode, renewalPeriod, lease, transactionTemplate, JobRunRecorder.noop());
    }

    /**
     * @param recorder where a run leaves word of what it renewed, expired and handed to dunning; a
     *                 job that records nothing runs exactly as it does without one
     */
    public SubscriptionRenewalJob(BillingTenantDirectory tenantDirectory, JobLock jobLock,
            TenantBillingService billingService, DunningService dunningService,
            PaymentCollectionService paymentCollectionService, PlanPriceProvider planPriceProvider,
            InvoiceNumberGenerator invoiceNumberGenerator, InvoiceDatastoreHelper invoiceHelper,
            TaxCalculator taxCalculator, TaxRule taxRule, RoundingMode roundingMode,
            Duration renewalPeriod, Duration lease, TransactionTemplate transactionTemplate,
            JobRunRecorder recorder) {
        this.recorder = Objects.requireNonNull(recorder, "recorder must not be null");
        this.tenantDirectory = Objects.requireNonNull(tenantDirectory, "tenantDirectory must not be null");
        this.jobLock = Objects.requireNonNull(jobLock, "jobLock must not be null");
        this.billingService = Objects.requireNonNull(billingService, "billingService must not be null");
        this.dunningService = Objects.requireNonNull(dunningService, "dunningService must not be null");
        this.paymentCollectionService = paymentCollectionService;
        this.planPriceProvider = planPriceProvider;
        this.invoiceNumberGenerator = Objects.requireNonNull(invoiceNumberGenerator,
                "invoiceNumberGenerator must not be null");
        this.invoiceHelper = Objects.requireNonNull(invoiceHelper, "invoiceHelper must not be null");
        this.taxCalculator = Objects.requireNonNull(taxCalculator, "taxCalculator must not be null");
        this.taxRule = taxRule;
        this.roundingMode = Objects.requireNonNull(roundingMode, "roundingMode must not be null");
        this.renewalPeriod = Objects.requireNonNull(renewalPeriod, "renewalPeriod must not be null");
        if (renewalPeriod.isZero() || renewalPeriod.isNegative()) {
            throw new IllegalArgumentException("renewalPeriod must be positive");
        }
        this.lease = Objects.requireNonNull(lease, "lease must not be null");
        if (lease.isZero() || lease.isNegative()) {
            throw new IllegalArgumentException("lease must be positive");
        }
        this.transactionTemplate = transactionTemplate;
        if (!jobLock.isDistributed()) {
            log.warn("SubscriptionRenewalJob is using a non-distributed JobLock ({}). In a multi-instance "
                    + "deployment every instance would run renewals unless a distributed JobLock is configured.",
                    jobLock.getClass().getSimpleName());
        }
    }

    /** Scheduled entry point; delegates to the lock-guarded {@link #run()}. */
    @Scheduled(fixedDelayString = "${holon.tenant.billing.renewal.interval-ms:3600000}",
            initialDelayString = "${holon.tenant.billing.renewal.initial-delay-ms:60000}")
    public void scheduledRun() {
        try {
            run();
        } catch (RuntimeException ex) {
            log.error("Scheduled subscription renewal failed: {}", ex.getMessage(), ex);
        }
    }

    /** Runs renewal at the current instant. */
    public RenewalRunReport run() {
        return run(Instant.now());
    }

    /**
     * Runs renewal at a logical instant.
     *
     * @param now logical time; must not be null
     * @return a summary of what happened; never null
     */
    public RenewalRunReport run(Instant now) {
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
            log.debug("Subscription renewal skipped: lock '{}' is held by another instance", LOCK_NAME);
            recordSkipped(startedAt, "the lock is held by another instance");
            return RenewalRunReport.notRun();
        }
        try (JobLockHandle handle = acquired.get()) {
            if (!handle.isHeld()) {
                log.warn("Subscription renewal skipped: lock '{}' is not held", LOCK_NAME);
                recordSkipped(startedAt, "the lock was not held on acquisition");
                return RenewalRunReport.notRun();
            }
            List<TenantDetails> tenants;
            try {
                tenants = listTenants();
            } catch (RuntimeException ex) {
                log.error("Subscription renewal could not list tenants: {}", ex.getMessage(), ex);
                // Nothing was renewed because nothing could be looked at: not a clean run.
                record(JobRun.partial(LOCK_NAME, startedAt, Instant.now(), 0L,
                        "the tenant list could not be read"));
                return new RenewalRunReport(0, 0, 0, 0, 1, false);
            }
            long scanned = 0;
            long renewed = 0;
            long expired = 0;
            long dunningStarted = 0;
            long failures = 0;
            boolean stoppedEarly = false;
            for (TenantDetails tenant : tenants) {
                if (!handle.isHeld()) {
                    log.warn("Subscription renewal lock '{}' was lost mid-run; stopping after {} tenant(s)",
                            LOCK_NAME, scanned);
                    stoppedEarly = true;
                    break;
                }
                scanned++;
                try {
                    // A scheduled cascade has no authenticated principal, while every billing
                    // write it drives (expire, saveInvoice, renewPeriod, dunning) is
                    // @RequiresPermission-guarded. Each tenant's work therefore enters an
                    // explicit system permission scope, nested inside the tenant binding and
                    // exited with this tenant's unit of work — it never leaks to other tenants
                    // or to the rest of the JVM.
                    TenantOutcome outcome = TenantContextTemplate.call(tenant,
                            () -> SystemPermissionContext.callAsSystem(
                                    () -> inTransaction(() -> renewTenant(tenant.tenantId(), now))));
                    switch (outcome) {
                        case RENEWED -> renewed++;
                        case EXPIRED -> expired++;
                        case DUNNING -> dunningStarted++;
                        case SKIPPED -> { /* nothing to do */ }
                    }
                } catch (RuntimeException ex) {
                    failures++;
                    log.error("Subscription renewal failed for tenant '{}': {}", tenant.tenantId(),
                            ex.getMessage(), ex);
                }
            }
            if (renewed > 0 || expired > 0 || dunningStarted > 0 || failures > 0) {
                log.info("Subscription renewal run: scanned={}, renewed={}, expired={}, dunning={}, failures={}",
                        scanned, renewed, expired, dunningStarted, failures);
            }
            // A run that stopped early, or lost tenants to failures, did not do what it was asked
            // to do: that is a partial run, never a clean one.
            long items = renewed + expired + dunningStarted;
            boolean clean = failures == 0 && !stoppedEarly;
            String detail = "renewed " + renewed + ", expired " + expired + " and started dunning for "
                    + dunningStarted + " subscription(s) across " + scanned + " tenant(s)"
                    + (stoppedEarly ? "; the lock was lost and the run stopped early" : "")
                    + (failures == 0 ? "" : "; " + failures + " tenant(s) failed");
            record(clean
                    ? JobRun.success(LOCK_NAME, startedAt, Instant.now(), items, detail)
                    : JobRun.partial(LOCK_NAME, startedAt, Instant.now(), items, detail));
            return new RenewalRunReport(scanned, renewed, expired, dunningStarted, failures, false);
        } catch (RuntimeException ex) {
            record(JobRun.failed(LOCK_NAME, startedAt, Instant.now(), ex));
            throw ex;
        }
    }

    private TenantOutcome renewTenant(String tenantId, Instant now) {
        Optional<Subscription> subscriptionOpt = billingService.findByTenant(tenantId);
        if (subscriptionOpt.isEmpty()) {
            return TenantOutcome.SKIPPED;
        }
        Subscription subscription = subscriptionOpt.get();
        return switch (subscription.status()) {
            case EXPIRED -> TenantOutcome.SKIPPED;
            case CANCELLED -> {
                if (subscription.periodEnd() != null && !now.isBefore(subscription.periodEnd())) {
                    billingService.expire(tenantId);
                    log.info("Expired cancelled subscription for tenant '{}' at period end {}",
                            tenantId, subscription.periodEnd());
                    yield TenantOutcome.EXPIRED;
                }
                yield TenantOutcome.SKIPPED;
            }
            case TRIALING -> {
                if (subscription.trialEnd() == null || now.isBefore(subscription.trialEnd())) {
                    yield TenantOutcome.SKIPPED;
                }
                yield handleOverdue(tenantId, subscription, subscription.trialEnd(), true, now);
            }
            case ACTIVE, PAST_DUE -> {
                if (subscription.periodEnd() == null || now.isBefore(subscription.periodEnd())) {
                    yield TenantOutcome.SKIPPED;
                }
                yield handleOverdue(tenantId, subscription, subscription.periodEnd(), false, now);
            }
        };
    }

    private TenantOutcome handleOverdue(String tenantId, Subscription subscription, Instant periodEnd,
            boolean trial, Instant now) {
        Instant paidSince = trial ? subscription.periodStart() : periodEnd;
        if (invoiceHelper.existsPaidInvoiceSince(tenantId, paidSince)) {
            return rollPeriod(tenantId, periodEnd, now);
        }
        String renewalRef = "renewal:" + tenantId + ":" + periodEnd.toEpochMilli();
        Optional<Invoice> existingInvoice = invoiceHelper.findByExternalRef(renewalRef);
        if (existingInvoice.isPresent()) {
            Invoice invoice = existingInvoice.get();
            if (invoice.isPaid()) {
                return rollPeriod(tenantId, periodEnd, now);
            }
            dunningService.onPaymentFailed(tenantId, invoice.invoiceId(), periodEnd);
            return TenantOutcome.DUNNING;
        }
        if (planPriceProvider == null) {
            log.error("No PlanPriceProvider configured; cannot invoice renewal for tenant '{}' (plan {}); "
                    + "starting dunning without an invoice so access is still bounded", tenantId,
                    subscription.plan());
            dunningService.onPaymentFailed(tenantId, null, periodEnd);
            return TenantOutcome.DUNNING;
        }
        Optional<PlanPrice> priceOpt = planPriceProvider.priceFor(tenantId, subscription.plan());
        if (priceOpt.isEmpty()) {
            log.error("No price configured for plan {} of tenant '{}'; cannot invoice renewal; starting "
                    + "dunning without an invoice so access is still bounded", subscription.plan(), tenantId);
            dunningService.onPaymentFailed(tenantId, null, periodEnd);
            return TenantOutcome.DUNNING;
        }
        PlanPrice price = priceOpt.get();
        BigDecimal net = price.amount().setScale(2, roundingMode);
        BigDecimal tax = BigDecimal.ZERO.setScale(2, roundingMode);
        if (taxRule != null) {
            TaxAmount taxAmount = taxCalculator.calculate(price.currency(), net, taxRule);
            tax = taxAmount.taxAmount().setScale(2, roundingMode);
        }
        BigDecimal total = net.add(tax).setScale(2, roundingMode);

        String invoiceId = invoiceNumberGenerator.nextInvoiceNumber(tenantId);
        Invoice invoice = Invoice.builder(invoiceId, tenantId)
                .amountDue(total)
                .currency(price.currency())
                .status(InvoiceStatus.OPEN)
                .issuedAt(now)
                .externalRef(renewalRef)
                .build();
        Invoice saved = billingService.saveInvoice(invoice);

        if (paymentCollectionService != null) {
            PaymentAttemptResult attempt = paymentCollectionService.payInvoice(tenantId,
                    saved.invoiceId(), "invoice:" + saved.invoiceId());
            if (attempt != null && attempt.outcome() != null && attempt.outcome().isPaid()) {
                return rollPeriod(tenantId, periodEnd, now);
            }
            log.info("Renewal payment for tenant '{}' did not succeed ({}: {}); starting dunning",
                    tenantId, attempt != null ? attempt.outcome() : "null",
                    attempt != null ? attempt.message() : "no result");
        } else {
            log.info("No payment collection configured; renewal invoice '{}' for tenant '{}' awaits "
                    + "manual payment and dunning has started", saved.invoiceId(), tenantId);
        }
        dunningService.onPaymentFailed(tenantId, saved.invoiceId(), periodEnd);
        return TenantOutcome.DUNNING;
    }

    private TenantOutcome rollPeriod(String tenantId, Instant oldPeriodEnd, Instant now) {
        Instant newPeriodEnd = oldPeriodEnd.plus(renewalPeriod);
        billingService.renewPeriod(tenantId, oldPeriodEnd, newPeriodEnd);
        // A previously open dunning case must be closed now that the period is paid; otherwise the
        // dunning job would later retry or suspend an active, paid subscription.
        dunningService.onPaymentSucceeded(tenantId, null, now);
        log.info("Renewed subscription for tenant '{}': new period {} -> {}", tenantId, oldPeriodEnd,
                newPeriodEnd);
        return TenantOutcome.RENEWED;
    }

    private List<TenantDetails> listTenants() {
        List<TenantDetails> tenants = TenantContext.callInPlatformScope(tenantDirectory::listTenants);
        return tenants != null ? tenants : List.of();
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

    private enum TenantOutcome {
        SKIPPED, RENEWED, EXPIRED, DUNNING
    }

    /**
     * Summary of one renewal run.
     *
     * @param scannedTenants   tenants examined
     * @param renewed          subscriptions whose period was advanced (paid)
     * @param expired          cancelled subscriptions expired at period end
     * @param dunningStarted   overdue subscriptions handed to dunning (unpaid)
     * @param failures         tenants whose processing threw
     * @param skipped          true when the job lock was not acquired / held
     */
    public record RenewalRunReport(long scannedTenants, long renewed, long expired,
            long dunningStarted, long failures, boolean skipped) {

        // Named notRun(), not skipped(): a static method with the same name as a record
        // component accessor is rejected by javac as an invalid accessor.
        static RenewalRunReport notRun() {
            return new RenewalRunReport(0, 0, 0, 0, 0, true);
        }
    }
}
