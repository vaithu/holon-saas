package com.holonplatform.multitenant.billing;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.billing.invoicing.InvoiceNumberGenerator;
import com.holonplatform.multitenant.billing.internal.InvoiceDatastoreHelper;
import com.holonplatform.multitenant.billing.pricing.PlanPrice;
import com.holonplatform.multitenant.billing.pricing.PlanPriceProvider;
import com.holonplatform.multitenant.billing.proration.ProrationCalculator;
import com.holonplatform.multitenant.billing.proration.ProrationResult;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;

import org.springframework.transaction.support.TransactionTemplate;

import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Higher-level subscription operations built on {@link TenantBillingService}: starting a trial
 * and changing plan mid-cycle with proration.
 *
 * <h2>Entitlement sync</h2>
 * <p>A prorated plan change delegates the actual plan change to
 * {@link TenantBillingService#changePlan(String, TenantPlan)} and does not publish its own plan
 * event: the existing after-commit {@code TenantPlanChangedEvent} emitted there is what keeps
 * {@code TenantDetails.plan()} (and therefore feature/quota checks) in step with billing.
 * Publishing a second event would duplicate that write path.
 *
 * <h2>Money is never guessed</h2>
 * <h2>Authorization</h2>
 * <p>Starting a trial and changing a plan are billing writes: both carry
 * {@code @RequiresPermission({"BILLING_MANAGE", "ADMIN"})}. Onboarding/bootstrap code that must
 * start a trial with no authenticated principal enters
 * {@link com.holonplatform.multitenant.permissions.SystemPermissionContext} explicitly.
 *
 * <p>Proration requires a {@link PlanPriceProvider} and a price for both the old and new plan.
 * A missing price, a currency mismatch, or a subscription without a bounded period fails the
 * change before the subscription is touched. A downgrade produces a negative net amount, which
 * is returned in {@link PlanChangeResult#proration()} rather than silently inventing a negative
 * invoice or an automatic refund.
 */
public class SubscriptionLifecycleService {

    private final TenantBillingService billingService;
    /** Null when no pricing is configured — prorated changes fail closed. */
    private final PlanPriceProvider priceProvider;
    private final InvoiceNumberGenerator invoiceNumberGenerator;
    private final InvoiceDatastoreHelper invoiceHelper;
    private final RoundingMode roundingMode;
    private final TransactionTemplate transactionTemplate;

    public SubscriptionLifecycleService(TenantBillingService billingService,
            PlanPriceProvider priceProvider, InvoiceNumberGenerator invoiceNumberGenerator,
            InvoiceDatastoreHelper invoiceHelper, RoundingMode roundingMode,
            TransactionTemplate transactionTemplate) {
        this.billingService = Objects.requireNonNull(billingService, "billingService must not be null");
        this.priceProvider = priceProvider;
        this.invoiceNumberGenerator = Objects.requireNonNull(invoiceNumberGenerator,
                "invoiceNumberGenerator must not be null");
        this.invoiceHelper = Objects.requireNonNull(invoiceHelper, "invoiceHelper must not be null");
        this.roundingMode = Objects.requireNonNull(roundingMode, "roundingMode must not be null");
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * Creates a subscription in {@link SubscriptionStatus#TRIALING} for the given plan.
     *
     * <p>The period and trial end are set to the same instant: a trial is a period with no
     * charge until {@code trialEnd}. When the trial ends the renewal job either collects the
     * first paid period (paid invoice) or moves the subscription to {@code PAST_DUE} and starts
     * dunning — it never silently flips the trial to {@code ACTIVE} without payment.
     *
     * @param tenantId    tenant; must not be null
     * @param plan        plan to trial; must not be null
     * @param now         trial start; must not be null
     * @param trialPeriod length of the trial; must be positive
     * @return the stored subscription
     * @throws TenantBillingException if the tenant already has a subscription or the input is invalid
     */
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public Subscription startTrial(String tenantId, TenantPlan plan, Instant now, Duration trialPeriod) {
        requireTenant(tenantId);
        Objects.requireNonNull(plan, "plan must not be null");
        Objects.requireNonNull(now, "now must not be null");
        Objects.requireNonNull(trialPeriod, "trialPeriod must not be null");
        if (trialPeriod.isZero() || trialPeriod.isNegative()) {
            throw new IllegalArgumentException("trialPeriod must be positive");
        }
        Instant trialEnd = now.plus(trialPeriod);
        Subscription trial = Subscription.builder(tenantId)
                .plan(plan)
                .status(SubscriptionStatus.TRIALING)
                .periodStart(now)
                .periodEnd(trialEnd)
                .trialEnd(trialEnd)
                .build();
        return billingService.save(trial);
    }

    /**
     * Changes the subscription's plan mid-cycle and raises a proration invoice when the new plan
     * costs more for the remainder of the period.
     *
     * <p>Idempotent for the same effective instant and plan: the proration invoice carries a
     * deterministic {@code externalRef} and is looked up before a new invoice number is
     * allocated, so replaying the call returns the existing invoice and does not consume a
     * number (keeping invoice numbering gap-free).
     *
     * @param tenantId tenant; must not be null
     * @param newPlan  target plan; must not be null
     * @param changeAt effective time; must be before the current period end
     * @return the outcome (updated subscription, proration breakdown, and invoice when due)
     * @throws TenantBillingException if there is no subscription, the plan cannot be changed, a
     *                               price is missing, periods are missing/ended, or currencies differ
     */
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public PlanChangeResult changePlanWithProration(String tenantId, TenantPlan newPlan, Instant changeAt) {
        requireTenant(tenantId);
        Objects.requireNonNull(newPlan, "newPlan must not be null");
        Objects.requireNonNull(changeAt, "changeAt must not be null");
        return inTransaction(() -> changePlanInternal(tenantId, newPlan, changeAt));
    }

    private PlanChangeResult changePlanInternal(String tenantId, TenantPlan newPlan, Instant changeAt) {
        Subscription current = billingService.findByTenant(tenantId)
                .orElseThrow(() -> new TenantBillingException(tenantId,
                        "No subscription found for tenant: " + tenantId));
        if (!current.status().canChangePlan()) {
            throw new TenantBillingException(tenantId,
                    "Cannot change the plan of a " + current.status() + " subscription for tenant '"
                            + tenantId + "': the subscription is no longer active");
        }
        if (current.plan() == newPlan) {
            return new PlanChangeResult(current, null, null);
        }
        if (priceProvider == null) {
            throw new TenantBillingException(tenantId,
                    "No PlanPriceProvider configured; refusing to prorate a plan change without prices");
        }
        PlanPrice oldPrice = priceProvider.priceFor(tenantId, current.plan())
                .orElseThrow(() -> new TenantBillingException(tenantId,
                        "No price configured for plan " + current.plan() + "; refusing to guess a proration"));
        PlanPrice newPrice = priceProvider.priceFor(tenantId, newPlan)
                .orElseThrow(() -> new TenantBillingException(tenantId,
                        "No price configured for plan " + newPlan + "; refusing to guess a proration"));
        if (!oldPrice.currency().equalsIgnoreCase(newPrice.currency())) {
            throw new TenantBillingException(tenantId,
                    "Cannot prorate between plans priced in different currencies ("
                            + oldPrice.currency() + " -> " + newPrice.currency() + ")");
        }
        if (current.periodStart() == null || current.periodEnd() == null) {
            throw new TenantBillingException(tenantId,
                    "Subscription for tenant '" + tenantId
                            + "' has no bounded billing period; refusing to prorate an open-ended period");
        }
        ProrationResult proration;
        try {
            proration = ProrationCalculator.calculate(tenantId, current.plan(), newPlan,
                    oldPrice.amount(), newPrice.amount(), oldPrice.currency(), current.periodStart(),
                    current.periodEnd(), changeAt, roundingMode);
        } catch (IllegalArgumentException ex) {
            throw new TenantBillingException(tenantId, "Cannot prorate plan change: " + ex.getMessage(), ex);
        }

        // Delegates the plan change (and its after-commit TenantPlanChangedEvent) to billing.
        Subscription updated = billingService.changePlan(tenantId, newPlan);

        Invoice prorationInvoice = null;
        if (proration.netDue().signum() > 0) {
            String externalRef = "proration:" + tenantId + ":" + current.periodStart().toEpochMilli()
                    + ":" + proration.effectiveAt().toEpochMilli() + ":" + newPlan.name();
            Optional<Invoice> existing = invoiceHelper.findByExternalRef(externalRef);
            if (existing.isPresent()) {
                prorationInvoice = existing.get();
            } else {
                String invoiceId = invoiceNumberGenerator.nextInvoiceNumber(tenantId);
                Invoice invoice = Invoice.builder(invoiceId, tenantId)
                        .amountDue(proration.netDue())
                        .currency(proration.currency())
                        .status(InvoiceStatus.OPEN)
                        .issuedAt(changeAt)
                        .externalRef(externalRef)
                        .build();
                prorationInvoice = billingService.saveInvoice(invoice);
            }
        }
        return new PlanChangeResult(updated, proration, prorationInvoice);
    }

    private static void requireTenant(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        if (tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId must not be blank");
        }
        TenantContext.requireMatchingTenant(tenantId);
    }

    private <T> T inTransaction(Supplier<T> action) {
        if (transactionTemplate == null) {
            return action.get();
        }
        return transactionTemplate.execute(status -> action.get());
    }

    /**
     * Outcome of a prorated plan change.
     *
     * @param subscription      the updated subscription (new plan, status preserved)
     * @param proration         proration breakdown, or null when the plan was unchanged
     * @param prorationInvoice  invoice raised for a positive net due, or null when no invoice was due
     */
    public record PlanChangeResult(Subscription subscription, ProrationResult proration,
            Invoice prorationInvoice) {
    }
}
