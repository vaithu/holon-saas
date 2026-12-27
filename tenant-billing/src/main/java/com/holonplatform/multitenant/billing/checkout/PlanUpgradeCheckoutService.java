package com.holonplatform.multitenant.billing.checkout;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.billing.Invoice;
import com.holonplatform.multitenant.billing.InvoiceLineItem;
import com.holonplatform.multitenant.billing.InvoiceStatus;
import com.holonplatform.multitenant.billing.PlanUpgrade;
import com.holonplatform.multitenant.billing.Subscription;
import com.holonplatform.multitenant.billing.TenantBillingException;
import com.holonplatform.multitenant.billing.TenantBillingService;
import com.holonplatform.multitenant.billing.internal.InvoiceDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.InvoiceLineItemDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.PlanUpgradeDatastoreHelper;
import com.holonplatform.multitenant.billing.invoicing.InvoiceNumberGenerator;
import com.holonplatform.multitenant.billing.pricing.PlanPrice;
import com.holonplatform.multitenant.billing.pricing.PlanPriceProvider;
import com.holonplatform.multitenant.billing.proration.ProrationCalculator;
import com.holonplatform.multitenant.billing.proration.ProrationResult;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The upgrade checkout: a plan change that is bought before it is applied.
 *
 * <h2>Why this is not the immediate plan change</h2>
 * <p>{@code SubscriptionLifecycleService.changePlanWithProration} switches the plan and raises an
 * invoice for the difference; the tenant is on the new plan before anyone has paid. That is right
 * for a downgrade (nothing is owed) and wrong for an upgrade: the features and quotas of a plan
 * nobody paid for would be live. This service does the same proration, but stops at the invoice:
 * it records a pending {@link PlanUpgrade} and leaves the plan alone. When the invoice is paid,
 * {@link InvoicePaidListener} applies the pending upgrade and issues the receipt.
 *
 * <h2>What it refuses</h2>
 * <ul>
 *   <li>A change whose net due is not positive. The checkout sells upgrades only; a downgrade is a
 *       credit owed to the tenant, and the platform returns that rather than inventing a negative
 *       invoice or an automatic refund - use the immediate plan change for it.</li>
 *   <li>A second pending upgrade for the same tenant: two invoices for two different target plans
 *       could both be paid, and only one of them could be applied.</li>
 *   <li>A missing price, a currency mismatch or a period that has already ended - the same
 *       fail-closed rules the immediate plan change applies. Money is never guessed.</li>
 * </ul>
 *
 * <h2>Authorization</h2>
 * <p>Starting a checkout raises an invoice, which is a billing write, so it carries
 * {@code @RequiresPermission({"BILLING_MANAGE", "ADMIN"})}. Reading a quote and reading the
 * pending upgrade are reads.
 */
public class PlanUpgradeCheckoutService {

    private static final Logger log = LoggerFactory.getLogger(PlanUpgradeCheckoutService.class);

    /** Prefix of the external reference an upgrade invoice carries. */
    static final String EXTERNAL_REF_PREFIX = "upgrade:";

    private final TenantBillingService billingService;
    /** Null when no pricing is configured - every quote and checkout then fails closed. */
    private final PlanPriceProvider priceProvider;
    private final InvoiceNumberGenerator invoiceNumberGenerator;
    private final InvoiceDatastoreHelper invoiceHelper;
    private final InvoiceLineItemDatastoreHelper lineItemHelper;
    private final PlanUpgradeDatastoreHelper upgradeHelper;
    private final RoundingMode roundingMode;
    private final TransactionTemplate transactionTemplate;

    public PlanUpgradeCheckoutService(TenantBillingService billingService, PlanPriceProvider priceProvider,
            InvoiceNumberGenerator invoiceNumberGenerator, InvoiceDatastoreHelper invoiceHelper,
            InvoiceLineItemDatastoreHelper lineItemHelper, PlanUpgradeDatastoreHelper upgradeHelper,
            RoundingMode roundingMode, TransactionTemplate transactionTemplate) {
        this.billingService = Objects.requireNonNull(billingService, "billingService must not be null");
        this.priceProvider = priceProvider;
        this.invoiceNumberGenerator = Objects.requireNonNull(invoiceNumberGenerator,
                "invoiceNumberGenerator must not be null");
        this.invoiceHelper = Objects.requireNonNull(invoiceHelper, "invoiceHelper must not be null");
        this.lineItemHelper = Objects.requireNonNull(lineItemHelper, "lineItemHelper must not be null");
        this.upgradeHelper = Objects.requireNonNull(upgradeHelper, "upgradeHelper must not be null");
        this.roundingMode = Objects.requireNonNull(roundingMode, "roundingMode must not be null");
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * Prices an upgrade without writing anything.
     *
     * @param tenantId tenant; must not be null
     * @param newPlan  target plan; must not be null
     * @return the quote, or empty when the change cannot be priced at all (no subscription, a
     *         subscription that cannot change plan, a missing price, mixed currencies, an ended
     *         period). A priced change the checkout will not sell comes back with
     *         {@link UpgradeQuote#payable()} false and a {@link UpgradeQuote#refusal()}.
     */
    public Optional<UpgradeQuote> quote(String tenantId, TenantPlan newPlan) {
        requireTenant(tenantId);
        Objects.requireNonNull(newPlan, "newPlan must not be null");
        Subscription current = billingService.findByTenant(tenantId).orElse(null);
        if (current == null || !current.status().canChangePlan()) {
            return Optional.empty();
        }
        if (current.plan() == newPlan) {
            return Optional.empty();
        }
        return price(tenantId, current, newPlan, Instant.now()).map(proration -> toQuote(current, proration));
    }

    /**
     * Starts the checkout: raises the invoice for the prorated upgrade and records the pending
     * upgrade the payment will apply.
     *
     * <p>Idempotent for the same plan and effective instant - the invoice carries a deterministic
     * external reference that is looked up before a number is allocated, so replaying the call
     * returns the same checkout and does not consume an invoice number.
     *
     * @param tenantId tenant; must not be null
     * @param newPlan  target plan; must not be null
     * @return the checkout: the pending upgrade, its invoice and the proration behind them
     * @throws TenantBillingException when the change cannot be priced, is not an upgrade, or the
     *                               tenant already has a pending upgrade
     */
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public UpgradeCheckout start(String tenantId, TenantPlan newPlan) {
        requireTenant(tenantId);
        Objects.requireNonNull(newPlan, "newPlan must not be null");
        return inTransaction(() -> startInternal(tenantId, newPlan, Instant.now()));
    }

    /** The tenant's upgrade that is waiting for its invoice to be paid, if there is one. */
    public Optional<PlanUpgrade> pendingUpgrade(String tenantId) {
        requireTenant(tenantId);
        return upgradeHelper.findPending(tenantId);
    }

    /** One page of the tenant's upgrades, newest first. */
    public java.util.List<PlanUpgrade> findUpgrades(String tenantId, int offset, int limit) {
        requireTenant(tenantId);
        if (offset < 0) {
            throw new IllegalArgumentException("offset must not be negative");
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be greater than zero");
        }
        return upgradeHelper.findByTenant(tenantId, offset, limit);
    }

    /**
     * Applies the pending upgrade of a paid invoice: switches the plan and marks the upgrade
     * applied.
     *
     * <p>The plan change comes first. If it fails, the upgrade stays {@code PENDING} and can be
     * retried; if it succeeds and the process stops before the row is marked, the retry finds the
     * tenant already on the target plan - which {@code changePlan} treats as nothing to do - and
     * marks it then. The guarded update means two concurrent confirmations cannot both apply it.
     *
     * @param tenantId  tenant; must not be null
     * @param invoiceId the paid invoice; must not be null
     * @return the applied upgrade, or empty when this invoice carries no pending upgrade
     * @throws TenantBillingException when the plan change is refused
     */
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public Optional<PlanUpgrade> applyPending(String tenantId, String invoiceId) {
        requireTenant(tenantId);
        Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        Optional<PlanUpgrade> pending = upgradeHelper.findById(invoiceId);
        if (pending.isEmpty() || !pending.get().status().isPending()) {
            return Optional.empty();
        }
        PlanUpgrade upgrade = pending.get();
        if (!upgrade.tenantId().equals(tenantId)) {
            throw new TenantBillingException(tenantId,
                    "Upgrade '" + invoiceId + "' belongs to another tenant; refusing to apply it");
        }
        billingService.changePlan(tenantId, upgrade.toPlan());
        Instant when = Instant.now();
        long affected = upgradeHelper.markApplied(upgrade, when);
        if (affected == 0) {
            // Another confirmation applied it between the read and the update.
            log.debug("Upgrade '{}' was applied concurrently", invoiceId);
            return upgradeHelper.findById(invoiceId);
        }
        log.info("Applied plan upgrade '{}' for tenant '{}': {} -> {}", invoiceId, tenantId, upgrade.fromPlan(),
                upgrade.toPlan());
        return Optional.of(upgrade.applied(when));
    }

    // ── internals ─────────────────────────────────────────────────────────────

    private UpgradeCheckout startInternal(String tenantId, TenantPlan newPlan, Instant now) {
        Subscription current = billingService.findByTenant(tenantId)
                .orElseThrow(() -> new TenantBillingException(tenantId,
                        "No subscription found for tenant: " + tenantId));
        if (!current.status().canChangePlan()) {
            throw new TenantBillingException(tenantId,
                    "Cannot change the plan of a " + current.status() + " subscription for tenant '" + tenantId
                            + "': the subscription is no longer active");
        }
        if (current.plan() == newPlan) {
            throw new TenantBillingException(tenantId,
                    "Tenant '" + tenantId + "' is already on plan " + newPlan);
        }
        Optional<PlanUpgrade> waiting = upgradeHelper.findPending(tenantId);
        if (waiting.isPresent()) {
            throw new TenantBillingException(tenantId,
                    "Tenant '" + tenantId + "' already has a pending upgrade to " + waiting.get().toPlan()
                            + " waiting for invoice '" + waiting.get().invoiceId()
                            + "' to be paid; pay or void that invoice before starting another");
        }
        ProrationResult proration = price(tenantId, current, newPlan, now)
                .orElseThrow(() -> new TenantBillingException(tenantId,
                        "The upgrade to " + newPlan + " cannot be priced: a price is missing, the currencies "
                                + "differ, or the billing period has ended. The platform never guesses money."));
        if (proration.netDue().signum() <= 0) {
            throw new TenantBillingException(tenantId, refusal(proration));
        }

        String externalRef = EXTERNAL_REF_PREFIX + tenantId + ":" + proration.periodStart().toEpochMilli() + ":"
                + proration.effectiveAt().toEpochMilli() + ":" + newPlan.name();
        Optional<Invoice> existing = invoiceHelper.findByExternalRef(externalRef);
        if (existing.isPresent()) {
            // A replay of the same checkout: the invoice is already raised, and the upgrade row with it.
            PlanUpgrade stored = upgradeHelper.findById(existing.get().invoiceId())
                    .orElseThrow(() -> new TenantBillingException(tenantId,
                            "Invoice '" + existing.get().invoiceId() + "' is already recorded as an upgrade invoice "
                                    + "but its upgrade row is missing; refusing to raise a second one"));
            return new UpgradeCheckout(stored, existing.get(), proration);
        }

        String invoiceId = invoiceNumberGenerator.nextInvoiceNumber(tenantId);
        Invoice invoice = billingService.saveInvoice(Invoice.builder(invoiceId, tenantId)
                .amountDue(proration.netDue())
                .currency(proration.currency())
                .status(InvoiceStatus.OPEN)
                .issuedAt(now)
                .externalRef(externalRef)
                .build());
        // The lines explain the total: what the new plan costs for the rest of the period, and
        // what the unused part of the old plan is worth. No tax is applied here - the immediate
        // prorated plan change does not apply tax either, and a checkout must not quietly differ.
        lineItemHelper.insert(line(invoiceId, tenantId, 1, "Upgrade to " + newPlan + " until " + day(proration.periodEnd()),
                proration.chargeAmount(), proration.currency(), now));
        lineItemHelper.insert(line(invoiceId, tenantId, 2,
                "Unused " + current.plan() + " plan from " + day(proration.effectiveAt()),
                proration.creditAmount().negate(), proration.currency(), now));
        PlanUpgrade upgrade = upgradeHelper.insert(PlanUpgrade.pending(invoiceId, tenantId, current.plan(), newPlan,
                proration.netDue(), proration.currency(), now));
        log.info("Started upgrade checkout for tenant '{}': {} -> {}, invoice '{}' for {} {}",
                tenantId, current.plan(), newPlan, invoiceId, proration.netDue(), proration.currency());
        return new UpgradeCheckout(upgrade, invoice, proration);
    }

    private Optional<ProrationResult> price(String tenantId, Subscription current, TenantPlan newPlan, Instant at) {
        if (priceProvider == null) {
            log.debug("No PlanPriceProvider: refusing to price an upgrade for tenant '{}'", tenantId);
            return Optional.empty();
        }
        Optional<PlanPrice> oldPrice = priceProvider.priceFor(tenantId, current.plan());
        Optional<PlanPrice> newPrice = priceProvider.priceFor(tenantId, newPlan);
        if (oldPrice.isEmpty() || newPrice.isEmpty()
                || !oldPrice.get().currency().equalsIgnoreCase(newPrice.get().currency())
                || current.periodStart() == null || current.periodEnd() == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(ProrationCalculator.calculate(tenantId, current.plan(), newPlan,
                    oldPrice.get().amount(), newPrice.get().amount(), oldPrice.get().currency(),
                    current.periodStart(), current.periodEnd(), at, roundingMode));
        } catch (IllegalArgumentException ex) {
            log.debug("Cannot price an upgrade for tenant '{}': {}", tenantId, ex.getMessage());
            return Optional.empty();
        }
    }

    private static UpgradeQuote toQuote(Subscription current, ProrationResult proration) {
        boolean payable = proration.netDue().signum() > 0;
        return new UpgradeQuote(proration.tenantId(), proration.fromPlan(), proration.toPlan(),
                current.status().name(), proration.periodStart(), proration.periodEnd(), proration.effectiveAt(),
                proration.oldPlanPrice(), proration.newPlanPrice(), proration.creditAmount(),
                proration.chargeAmount(), proration.netDue(), proration.currency(), payable,
                payable ? null : refusal(proration));
    }

    /**
     * A date-only label for an invoice line. The lines are read by a person on an invoice and on the
     * receipt, where a period boundary written as a full instant is noise; the exact instants stay in
     * the proration and in the upgrade row.
     */
    private static String day(Instant instant) {
        return instant == null ? "" : DateTimeFormatter.ISO_LOCAL_DATE.format(instant.atOffset(ZoneOffset.UTC));
    }

    private static String refusal(ProrationResult proration) {
        return "Changing to " + proration.toPlan() + " costs no more than the current plan for the rest of the "
                + "period (net due " + proration.netDue() + " " + proration.currency()
                + "). The checkout only sells upgrades; use the immediate plan change instead.";
    }

    private static InvoiceLineItem line(String invoiceId, String tenantId, int number, String description,
            BigDecimal amount, String currency, Instant createdAt) {
        return new InvoiceLineItem(invoiceId + "-L" + number, invoiceId, tenantId, number, description, null, null,
                null, amount, BigDecimal.ZERO.setScale(2, RoundingMode.UNNECESSARY), currency, createdAt);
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
     * A started checkout.
     *
     * @param upgrade   the pending upgrade the payment will apply
     * @param invoice   the invoice raised for it
     * @param proration the proration the invoice was raised from
     */
    public record UpgradeCheckout(PlanUpgrade upgrade, Invoice invoice, ProrationResult proration) {
    }
}
