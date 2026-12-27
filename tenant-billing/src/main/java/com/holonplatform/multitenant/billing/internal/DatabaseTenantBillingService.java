package com.holonplatform.multitenant.billing.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.billing.Invoice;
import com.holonplatform.multitenant.billing.Subscription;
import com.holonplatform.multitenant.billing.SubscriptionStatus;
import com.holonplatform.multitenant.billing.TenantBillingException;
import com.holonplatform.multitenant.billing.TenantBillingService;
import com.holonplatform.multitenant.billing.event.InvoicePaidEvent;
import com.holonplatform.multitenant.event.TenantPlanChangedEvent;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Database-backed {@link TenantBillingService} implementation using Holon Datastore.
 *
 * <p>Persists subscription and invoice data to the relational database via
 * {@link SubscriptionDatastoreHelper} and {@link InvoiceDatastoreHelper}.
 *
 * <h2>Subscription lifecycle</h2>
 * <p>Status changes are validated against
 * {@link SubscriptionStatus#canTransitionTo(SubscriptionStatus)} and written with a
 * compare-and-set {@code UPDATE} filtered on the status the service read
 * ({@link SubscriptionDatastoreHelper#transition(Subscription, Subscription)}). An invalid
 * transition, or a concurrent change that makes the read stale, raises
 * {@link TenantBillingException} instead of writing a status the caller did not derive from the
 * current row.
 *
 * <h2>Plan is a single source of truth</h2>
 * <p>Feature and quota checks read {@link com.holonplatform.multitenant.TenantDetails#plan()},
 * not the subscription row. {@link #changePlan(String, TenantPlan)} therefore publishes a
 * {@link TenantPlanChangedEvent} — after the transaction commits, never before — so the module
 * that owns the tenant record can update it and evict its cache. Without that, a tenant would
 * be billed for one plan and authorized for another.
 *
 * <h2>Authorization</h2>
 * <p>Every write method is guarded with {@code @RequiresPermission({"BILLING_MANAGE", "ADMIN"})}
 * (ADMIN/OWNER hold the wildcard {@code "*"} grant, so they pass). Reads stay tenant-scoped only:
 * a member of the tenant may inspect its own subscription and invoices, but changing the plan,
 * cancelling, expiring, renewing, deleting or settling an invoice requires a billing manager.
 * Scheduled jobs and payment webhooks have no human principal and therefore execute these
 * methods inside {@link com.holonplatform.multitenant.permissions.SystemPermissionContext}; the
 * guard is not weakened for HTTP-facing callers. Enforcement relies on the {@code PermissionAspect}
 * being registered (tenant-permissions auto-configuration) — without AOP the annotations are inert,
 * exactly as for {@code tenant-settings}.</p>
 *
 * <h2>Invoices</h2>
 * <p>Invoice rows are append-only apart from the one legal in-place change, the transition to
 * {@link com.holonplatform.multitenant.billing.InvoiceStatus#PAID}, which is applied as a
 * guarded {@code UPDATE ... WHERE status <> 'PAID'} so it can never be reverted or overwritten.
 */
@Service
public class DatabaseTenantBillingService implements TenantBillingService {

    private static final Logger log = LoggerFactory.getLogger(DatabaseTenantBillingService.class);

    private final SubscriptionDatastoreHelper subscriptionDatastoreHelper;
    private final InvoiceDatastoreHelper invoiceDatastoreHelper;
    private final ApplicationEventPublisher eventPublisher;
    /**
     * The tables the checkout added later. Null when the service was built without them (an older
     * caller, or a context that registers no such helper): {@code deleteAll} then leaves them
     * alone rather than failing, which is what it did before they existed.
     */
    private final PaymentReceiptDatastoreHelper receiptDatastoreHelper;
    private final PlanUpgradeDatastoreHelper upgradeDatastoreHelper;
    private final PaymentRefundDatastoreHelper refundDatastoreHelper;

    /**
     * Creates a service that never publishes {@link TenantPlanChangedEvent}.
     *
     * @deprecated use
     *             {@link #DatabaseTenantBillingService(SubscriptionDatastoreHelper, InvoiceDatastoreHelper, ApplicationEventPublisher)};
     *             without a publisher a plan change is invisible to feature and quota checks.
     */
    @Deprecated
    public DatabaseTenantBillingService(SubscriptionDatastoreHelper subscriptionDatastoreHelper,
            InvoiceDatastoreHelper invoiceDatastoreHelper) {
        this(subscriptionDatastoreHelper, invoiceDatastoreHelper, event -> {
            // no-op publisher: kept for source compatibility only
        });
    }

    public DatabaseTenantBillingService(SubscriptionDatastoreHelper subscriptionDatastoreHelper,
            InvoiceDatastoreHelper invoiceDatastoreHelper,
            ApplicationEventPublisher eventPublisher) {
        this(subscriptionDatastoreHelper, invoiceDatastoreHelper, eventPublisher, null, null, null);
    }

    /**
     * The service with the helpers of the tables the upgrade checkout added, so that
     * {@link #deleteAll(String)} removes a tenant's receipts, upgrades and refunds too.
     *
     * <p>Additive constructor: the earlier ones delegate here without those helpers, so a caller
     * that built the service before those tables existed keeps working.
     */
    public DatabaseTenantBillingService(SubscriptionDatastoreHelper subscriptionDatastoreHelper,
            InvoiceDatastoreHelper invoiceDatastoreHelper,
            ApplicationEventPublisher eventPublisher,
            PaymentReceiptDatastoreHelper receiptDatastoreHelper,
            PlanUpgradeDatastoreHelper upgradeDatastoreHelper,
            PaymentRefundDatastoreHelper refundDatastoreHelper) {
        this.subscriptionDatastoreHelper = Objects.requireNonNull(subscriptionDatastoreHelper,
                "subscriptionDatastoreHelper must not be null");
        this.invoiceDatastoreHelper = Objects.requireNonNull(invoiceDatastoreHelper,
                "invoiceDatastoreHelper must not be null");
        this.eventPublisher = Objects.requireNonNull(eventPublisher,
                "eventPublisher must not be null");
        this.receiptDatastoreHelper = receiptDatastoreHelper;
        this.upgradeDatastoreHelper = upgradeDatastoreHelper;
        this.refundDatastoreHelper = refundDatastoreHelper;
    }

    // ── Subscription CRUD ─────────────────────────────────────────────────────

    /**
     * Creates the subscription for a tenant.
     *
     * <p>Deliberately not an upsert: saving over an existing subscription is exactly how a stale
     * read would overwrite a concurrent change, and how a cancelled subscription would be
     * resurrected. Re-saving the identical subscription is a no-op; saving a <em>different</em>
     * one over an existing row is refused — use {@link #changePlan}, {@link #cancel} or
     * {@link #expire}.
     */
    @Override
    @Transactional
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public Subscription save(Subscription subscription) {
        Objects.requireNonNull(subscription, "subscription must not be null");
        String tenantId = subscription.tenantId();
        TenantContext.requireMatchingTenant(tenantId);

        Optional<Subscription> existing = subscriptionDatastoreHelper.findByTenantId(tenantId);
        if (existing.isPresent()) {
            Subscription current = existing.get();
            if (current.equals(subscription)) {
                log.debug("Subscription for tenant '{}' is unchanged", tenantId);
                return current;
            }
            throw new TenantBillingException(tenantId,
                    "A subscription already exists for tenant '" + tenantId + "' (status "
                            + current.status() + "); use changePlan/cancel/expire instead of "
                            + "overwriting it");
        }

        Subscription stored = subscriptionDatastoreHelper.insert(subscription);
        log.info("Created subscription for tenant '{}': plan={}, status={}",
                tenantId, subscription.plan(), subscription.status());
        return stored;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Subscription> findByTenant(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        return subscriptionDatastoreHelper.findByTenantId(tenantId);
    }

    /**
     * Moves a live subscription to another plan.
     *
     * <p>The status is <em>preserved</em>: a plan change does not activate a trial, a past-due
     * subscription, or a cancelled one. A {@link SubscriptionStatus#CANCELLED} or
     * {@link SubscriptionStatus#EXPIRED} subscription is refused outright — that is a
     * resurrection, not a plan change.
     *
     * <p>On success a {@link TenantPlanChangedEvent} is published after commit.
     */
    @Override
    @Transactional
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public Subscription changePlan(String tenantId, TenantPlan newPlan) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(newPlan, "newPlan must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        Subscription current = require(tenantId);
        if (!current.status().canChangePlan()) {
            throw new TenantBillingException(tenantId,
                    "Cannot change the plan of a " + current.status() + " subscription for tenant '"
                            + tenantId + "': the subscription is no longer active. Create a new "
                            + "subscription instead.");
        }
        if (current.plan() == newPlan) {
            log.debug("Tenant '{}' is already on plan {}", tenantId, newPlan);
            return current;
        }

        Subscription updated = current.withPlan(newPlan);
        applyTransition(current, updated, "plan change");

        publishPlanChangedAfterCommit(tenantId, current.plan(), newPlan);
        log.info("Changed plan for tenant '{}' from {} to {} (status unchanged: {})",
                tenantId, current.plan(), newPlan, updated.status());
        return updated;
    }

    /**
     * Cancels the subscription, recording {@code cancelledAt}.
     *
     * <p>Idempotent: cancelling an already cancelled subscription returns it untouched, so the
     * original cancellation timestamp is preserved. An already expired subscription is refused.
     */
    @Override
    @Transactional
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public Subscription cancel(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        Subscription current = require(tenantId);
        if (current.status() == SubscriptionStatus.CANCELLED) {
            log.debug("Subscription for tenant '{}' is already cancelled", tenantId);
            return current;
        }
        if (!current.status().canTransitionTo(SubscriptionStatus.CANCELLED)) {
            throw new TenantBillingException(tenantId,
                    "Cannot cancel a " + current.status() + " subscription for tenant '"
                            + tenantId + "'");
        }

        Instant now = Instant.now();
        Subscription updated = current.withStatus(SubscriptionStatus.CANCELLED,
                current.cancelledAt() != null ? current.cancelledAt() : now);
        applyTransition(current, updated, "cancellation");
        log.info("Cancelled subscription for tenant '{}' at {}", tenantId, updated.cancelledAt());
        return updated;
    }

    /**
     * Expires the subscription.
     *
     * <p>Idempotent: expiring an already expired subscription returns it untouched.
     * {@link SubscriptionStatus#EXPIRED} is terminal — nothing in this service can move a
     * subscription out of it.
     */
    @Override
    @Transactional
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public Subscription expire(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        Subscription current = require(tenantId);
        if (current.status() == SubscriptionStatus.EXPIRED) {
            log.debug("Subscription for tenant '{}' is already expired", tenantId);
            return current;
        }
        if (!current.status().canTransitionTo(SubscriptionStatus.EXPIRED)) {
            throw new TenantBillingException(tenantId,
                    "Cannot expire a " + current.status() + " subscription for tenant '"
                            + tenantId + "'");
        }

        Subscription updated = current.withStatus(SubscriptionStatus.EXPIRED);
        applyTransition(current, updated, "expiry");
        log.info("Expired subscription for tenant '{}'", tenantId);
        return updated;
    }

    /**
     * Marks a live subscription as {@link SubscriptionStatus#PAST_DUE}.
     *
     * <p>Uses the same compare-and-set write as every other transition, so a dunning job that
     * read a stale subscription loses the race loudly instead of overwriting a cancellation.
     */
    @Override
    @Transactional
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public Subscription markPastDue(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        Subscription current = require(tenantId);
        if (current.status() == SubscriptionStatus.PAST_DUE) {
            return current;
        }
        if (!current.status().canTransitionTo(SubscriptionStatus.PAST_DUE)) {
            throw new TenantBillingException(tenantId,
                    "Cannot mark a " + current.status() + " subscription as PAST_DUE for tenant '"
                            + tenantId + "'");
        }

        Subscription updated = current.withStatus(SubscriptionStatus.PAST_DUE);
        applyTransition(current, updated, "past-due marking");
        log.info("Marked subscription for tenant '{}' as PAST_DUE", tenantId);
        return updated;
    }

    /**
     * Reactivates a past-due (or trialing) subscription after payment succeeds.
     *
     * <p>A cancelled or expired subscription is refused: receiving money for an ended
     * subscription must not resurrect it — that is a new subscription.
     */
    @Override
    @Transactional
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public Subscription reactivate(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        Subscription current = require(tenantId);
        if (current.status() == SubscriptionStatus.ACTIVE) {
            return current;
        }
        if (!current.status().canTransitionTo(SubscriptionStatus.ACTIVE)) {
            throw new TenantBillingException(tenantId,
                    "Cannot reactivate a " + current.status() + " subscription for tenant '"
                            + tenantId + "'");
        }

        Subscription updated = current.withStatus(SubscriptionStatus.ACTIVE);
        applyTransition(current, updated, "reactivation");
        log.info("Reactivated subscription for tenant '{}'", tenantId);
        return updated;
    }

    /**
     * Moves a live subscription's period forward and sets it ACTIVE.
     *
     * <p>Renewal is only called after payment for the new period is confirmed. The period-end
     * compare-and-set guard means two instances renewing the same subscription cannot both
     * succeed: the loser sees affected count 0 and fails rather than double-advancing.
     */
    @Override
    @Transactional
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public Subscription renewPeriod(String tenantId, Instant newPeriodStart, Instant newPeriodEnd) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(newPeriodStart, "newPeriodStart must not be null");
        Objects.requireNonNull(newPeriodEnd, "newPeriodEnd must not be null");
        if (!newPeriodEnd.isAfter(newPeriodStart)) {
            throw new IllegalArgumentException("newPeriodEnd must be after newPeriodStart");
        }
        TenantContext.requireMatchingTenant(tenantId);

        Subscription current = require(tenantId);
        if (!current.status().canTransitionTo(SubscriptionStatus.ACTIVE)) {
            throw new TenantBillingException(tenantId,
                    "Cannot renew a " + current.status() + " subscription for tenant '" + tenantId + "'");
        }
        if (current.periodEnd() == null) {
            throw new TenantBillingException(tenantId,
                    "Cannot renew an open-ended subscription for tenant '" + tenantId
                            + "': periodEnd is null");
        }

        long affected = subscriptionDatastoreHelper.updateBillingPeriod(current, newPeriodStart,
                newPeriodEnd, SubscriptionStatus.ACTIVE);
        if (affected == 0) {
            throw new TenantBillingException(tenantId,
                    "Concurrent modification detected during renewal for tenant '" + tenantId
                            + "': the subscription period or status changed underneath; reload and retry");
        }

        Subscription updated = current.withBillingPeriod(newPeriodStart, newPeriodEnd,
                SubscriptionStatus.ACTIVE);
        log.info("Renewed subscription for tenant '{}': period {} -> {}", tenantId, newPeriodStart,
                newPeriodEnd);
        return updated;
    }

    // ── Invoice tracking ──────────────────────────────────────────────────────

    /**
     * Records an invoice, idempotently.
     *
     * <ul>
     *   <li>When an invoice with the same {@code externalRef} already exists it is treated as the
     *       same invoice — a payment provider replaying a callback cannot create a second row.</li>
     *   <li>When an invoice with the same {@code invoiceId} already exists, an identical copy is
     *       a no-op replay; a copy that carries the transition to PAID settles it through the
     *       guarded update; anything else is refused, because an already issued invoice must not
     *       be rewritten.</li>
     *   <li>A {@link com.holonplatform.multitenant.billing.InvoiceStatus#PAID} invoice is final:
     *       a stale OPEN copy cannot revert it.</li>
     * </ul>
     */
    @Override
    @Transactional
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public Invoice saveInvoice(Invoice invoice) {
        Objects.requireNonNull(invoice, "invoice must not be null");
        TenantContext.requireMatchingTenant(invoice.tenantId());

        if (hasText(invoice.externalRef())) {
            Optional<Invoice> byReference = invoiceDatastoreHelper.findByExternalRef(invoice.externalRef());
            if (byReference.isPresent()) {
                Invoice existing = byReference.get();
                requireSameTenant(existing, invoice.tenantId(), "external reference '" + invoice.externalRef() + "'");
                return reconcile(existing, invoice, true);
            }
        }

        Optional<Invoice> byId = invoiceDatastoreHelper.findById(invoice.invoiceId());
        if (byId.isPresent()) {
            Invoice existing = byId.get();
            requireSameTenant(existing, invoice.tenantId(), "invoice id '" + invoice.invoiceId() + "'");
            return reconcile(existing, invoice, false);
        }

        Invoice stored = invoiceDatastoreHelper.insert(invoice);
        log.info("Saved invoice '{}' for tenant '{}'", invoice.invoiceId(), invoice.tenantId());
        return stored;
    }

    /**
     * Settles an invoice through the guarded, monotonic transition to
     * {@link com.holonplatform.multitenant.billing.InvoiceStatus#PAID}.
     *
     * @param tenantId  the tenant; must not be null
     * @param invoiceId the invoice to settle; must not be null
     * @param paidAt    when the payment was recorded; {@code now} when null
     * @return the settled invoice
     * @throws TenantBillingException when the invoice does not exist or belongs to another tenant
     */
    @Override
    @Transactional
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public Invoice markInvoicePaid(String tenantId, String invoiceId, Instant paidAt) {
        return markInvoicePaid(tenantId, invoiceId, paidAt, null);
    }

    /**
     * {@inheritDoc}
     *
     * <p>Publishes an {@link InvoicePaidEvent} after the transaction commits, but only when this
     * call is the one that moved the invoice to {@code PAID}: a replayed confirmation of an
     * already-settled invoice changes nothing and must not re-trigger the listeners. The charge
     * reference is carried through so the receipt can name the provider charge that settled it.
     */
    @Override
    @Transactional
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public Invoice markInvoicePaid(String tenantId, String invoiceId, Instant paidAt, String providerChargeRef) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        Invoice existing = invoiceDatastoreHelper.findById(invoiceId)
                .orElseThrow(() -> new TenantBillingException(tenantId,
                        "No invoice '" + invoiceId + "' found for tenant '" + tenantId + "'"));
        requireSameTenant(existing, tenantId, "invoice id '" + invoiceId + "'");

        if (existing.isPaid()) {
            // Monotonic: already settled, keep the original paidAt.
            return existing;
        }
        return settle(existing, paidAt != null ? paidAt : Instant.now(), providerChargeRef);
    }

    /**
     * Returns a page of invoices, newest first, with the pagination applied in the query.
     */
    @Override
    @Transactional(readOnly = true)
    public List<Invoice> findInvoices(String tenantId, int offset, int limit) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        if (offset < 0) {
            throw new IllegalArgumentException("offset must not be negative");
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be greater than zero");
        }
        return invoiceDatastoreHelper.findByTenant(tenantId, offset, limit);
    }

    @Override
    @Transactional(readOnly = true)
    public long countInvoices(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        return invoiceDatastoreHelper.countByTenant(tenantId);
    }

    /**
     * Reads one invoice of one tenant. An invoice of another tenant is answered as absent: a read
     * says what the tenant has, and the tenant does not have that invoice.
     */
    @Override
    @Transactional(readOnly = true)
    public Optional<Invoice> findInvoice(String tenantId, String invoiceId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        return invoiceDatastoreHelper.findById(invoiceId)
                .filter(invoice -> invoice.tenantId().equals(tenantId));
    }

    // ── Cleanup ───────────────────────────────────────────────────────────────

    /**
     * Removes all billing data for a tenant with bulk deletes.
     */
    @Override
    @Transactional
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public void deleteAll(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        long subscriptions = subscriptionDatastoreHelper.deleteByTenantId(tenantId);
        long invoices = invoiceDatastoreHelper.deleteByTenantId(tenantId);
        // The records the checkout added are billing data of the same tenant: leaving them behind
        // would keep the receipts of payments whose invoices are gone. They are deleted after the
        // invoices they refer to, and only when this service was built with their helpers.
        long receipts = receiptDatastoreHelper == null ? 0L : receiptDatastoreHelper.deleteByTenantId(tenantId);
        long upgrades = upgradeDatastoreHelper == null ? 0L : upgradeDatastoreHelper.deleteByTenantId(tenantId);
        long refunds = refundDatastoreHelper == null ? 0L : refundDatastoreHelper.deleteByTenantId(tenantId);
        log.info("Deleted {} subscription(s), {} invoice(s), {} receipt(s), {} upgrade(s) and {} refund(s) "
                + "for tenant '{}'", subscriptions, invoices, receipts, upgrades, refunds, tenantId);
    }

    // ── Internal ──────────────────────────────────────────────────────────────

    private Subscription require(String tenantId) {
        return subscriptionDatastoreHelper.findByTenantId(tenantId)
                .orElseThrow(() -> new TenantBillingException(tenantId,
                        "No subscription found for tenant: " + tenantId));
    }

    /**
     * Writes a validated status transition with a compare-and-set update and fails loudly when
     * the row changed underneath.
     */
    private void applyTransition(Subscription current, Subscription desired, String operation) {
        long affected = subscriptionDatastoreHelper.transition(current, desired);
        if (affected == 0) {
            throw new TenantBillingException(current.tenantId(),
                    "Concurrent modification detected during " + operation + " for tenant '"
                            + current.tenantId() + "': the subscription is no longer in status "
                            + current.status() + "; reload and retry");
        }
    }

    /**
     * Reconciles an already stored invoice with a submitted copy, applying the idempotency and
     * monotonicity rules documented on {@link #saveInvoice(Invoice)}.
     */
    private Invoice reconcile(Invoice existing, Invoice submitted, boolean matchedByExternalRef) {
        if (existing.equals(submitted)) {
            return existing; // idempotent replay
        }
        if (existing.isPaid()) {
            if (!submitted.isPaid()) {
                throw new TenantBillingException(existing.tenantId(),
                        "Invoice '" + existing.invoiceId() + "' is already PAID and cannot revert to "
                                + submitted.status());
            }
            return existing; // second confirmation of the same payment — keep the first paidAt
        }
        if (submitted.isPaid()) {
            // An external billing system replaying a paid invoice settles it here too, so this
            // path publishes the same event as a gateway payment - without a charge reference,
            // because none was given.
            return settle(existing, submitted.paidAt() != null ? submitted.paidAt() : Instant.now(), null);
        }
        if (matchedByExternalRef) {
            // The billing system's reference identifies one invoice; a replayed callback for the
            // same reference is the same invoice, whatever local id the replay carries.
            log.debug("Invoice '{}' already recorded under external reference '{}'",
                    existing.invoiceId(), existing.externalRef());
            return existing;
        }
        throw new TenantBillingException(existing.tenantId(),
                "Invoice '" + existing.invoiceId() + "' already exists and differs from the submitted "
                        + "copy; issued invoices are append-only until they are paid");
    }

    /**
     * Applies the guarded PAID transition.
     */
    private Invoice settle(Invoice existing, Instant paidAt, String providerChargeRef) {
        long affected = invoiceDatastoreHelper.markPaid(existing.invoiceId(), paidAt);
        if (affected == 0) {
            // Someone else settled it between the read and the update — return their result.
            // They published the event; publishing it again here would re-run the listeners.
            Invoice settled = invoiceDatastoreHelper.findById(existing.invoiceId()).orElse(existing);
            if (settled.isPaid()) {
                log.debug("Invoice '{}' was settled concurrently", existing.invoiceId());
                return settled;
            }
            throw new TenantBillingException(existing.tenantId(),
                    "Could not mark invoice '" + existing.invoiceId()
                            + "' as paid (concurrent modification)");
        }
        Invoice paid = existing.markPaid(paidAt);
        log.info("Invoice '{}' for tenant '{}' marked PAID", paid.invoiceId(), paid.tenantId());
        publishInvoicePaidAfterCommit(paid.tenantId(), paid.invoiceId(), paid.paidAt(), providerChargeRef);
        return paid;
    }

    private void requireSameTenant(Invoice invoice, String tenantId, String what) {
        if (!invoice.tenantId().equals(tenantId)) {
            throw new TenantBillingException(tenantId,
                    what + " belongs to another tenant; refusing to touch it");
        }
    }

    /**
     * Publishes {@link TenantPlanChangedEvent} once the surrounding transaction has committed,
     * so listeners never react to (or update the tenant record for) a plan change that rolls
     * back.
     */
    private void publishPlanChangedAfterCommit(String tenantId, TenantPlan previousPlan, TenantPlan newPlan) {
        TenantPlanChangedEvent event =
                new TenantPlanChangedEvent(this, tenantId, previousPlan, newPlan);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    eventPublisher.publishEvent(event);
                }
            });
        } else {
            eventPublisher.publishEvent(event);
        }
    }

    /**
     * Publishes {@link InvoicePaidEvent} once the surrounding transaction has committed, so a
     * listener never reacts to a payment that rolled back. Published immediately when there is
     * no transaction to wait for.
     */
    private void publishInvoicePaidAfterCommit(String tenantId, String invoiceId, Instant paidAt,
            String providerChargeRef) {
        InvoicePaidEvent event =
                new InvoicePaidEvent(this, tenantId, invoiceId, paidAt, providerChargeRef);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    eventPublisher.publishEvent(event);
                }
            });
        } else {
            eventPublisher.publishEvent(event);
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
