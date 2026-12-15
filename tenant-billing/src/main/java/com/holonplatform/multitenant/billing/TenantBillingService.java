package com.holonplatform.multitenant.billing;

import com.holonplatform.multitenant.TenantPlan;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Service for managing tenant subscription lifecycle.
 *
 * <h2>Subscription state machine</h2>
 * <p>Status is never set blindly: every method validates the transition against
 * {@link SubscriptionStatus#canTransitionTo(SubscriptionStatus)} and refuses anything else
 * with a {@link TenantBillingException}. In particular a {@link SubscriptionStatus#CANCELLED}
 * or {@link SubscriptionStatus#EXPIRED} subscription is never resurrected, and a plan change
 * preserves the current status instead of forcing {@link SubscriptionStatus#ACTIVE}.
 *
 * <h2>Plan changes and entitlements</h2>
 * <p>{@link com.holonplatform.multitenant.TenantDetails#plan()} — not the subscription row — is
 * what {@code @RequiresPlan}/{@code @CheckTenantFeature} and the quota checks read, so
 * {@link #changePlan(String, TenantPlan)} publishes a
 * {@link com.holonplatform.multitenant.event.TenantPlanChangedEvent} after the transaction
 * commits. Implementations that do not publish it leave billing and entitlements diverged.
 *
 * <h2>Invoices</h2>
 * <p>Invoice writes are idempotent (the {@code invoiceId} and the {@code externalRef} both act
 * as idempotency keys) and the transition to {@link InvoiceStatus#PAID} is monotonic: a stale
 * copy of an invoice can never revert it to {@link InvoiceStatus#OPEN}.
 *
 * <h2>Lazy-load principle</h2>
 * <p>All history listings accept {@code offset} and {@code limit}, which implementations apply
 * in the query rather than in memory. Count is a separate explicit call.
 */
public interface TenantBillingService {

    // ── Subscription CRUD ─────────────────────────────────────────────────────

    /**
     * Creates the subscription for a tenant.
     *
     * <p>Not an upsert: when a subscription already exists for the tenant, an identical copy is
     * returned unchanged (idempotent) and a differing one is refused with a
     * {@link TenantBillingException} — overwriting it is how a stale read loses a concurrent
     * change and how a cancelled subscription gets resurrected. Use {@link #changePlan},
     * {@link #cancel} or {@link #expire} to modify an existing subscription.
     *
     * @param subscription the new subscription; must not be null
     * @return the stored subscription
     */
    Subscription save(Subscription subscription);

    /**
     * Returns the current subscription for the tenant, or empty if none.
     *
     * @param tenantId tenant; must not be null
     */
    Optional<Subscription> findByTenant(String tenantId);

    /**
     * Changes the plan of a live subscription.
     *
     * <p>The current status is preserved (see {@link SubscriptionStatus#canChangePlan()}); a
     * {@link SubscriptionStatus#CANCELLED} or {@link SubscriptionStatus#EXPIRED} subscription
     * cannot change plan. A {@link com.holonplatform.multitenant.event.TenantPlanChangedEvent}
     * is published after commit so the tenant record — the entitlement source of truth — stays
     * in sync.
     *
     * @param tenantId tenant; must not be null
     * @param newPlan  target plan; must not be null
     * @return updated subscription
     * @throws TenantBillingException if no subscription exists for the tenant, or the current
     *                               status does not allow a plan change
     */
    Subscription changePlan(String tenantId, TenantPlan newPlan);

    /**
     * Cancels the subscription. Status transitions to {@link SubscriptionStatus#CANCELLED} and
     * the cancellation timestamp is recorded. Access continues until
     * {@link Subscription#periodEnd()}.
     *
     * <p>Idempotent: an already cancelled subscription is returned untouched, with its original
     * cancellation timestamp.
     *
     * @param tenantId tenant; must not be null
     * @return updated subscription
     * @throws TenantBillingException if no subscription exists, or the current status cannot be
     *                               cancelled
     */
    Subscription cancel(String tenantId);

    /**
     * Marks a subscription as expired.
     *
     * <p>Idempotent; {@link SubscriptionStatus#EXPIRED} is terminal and nothing moves a
     * subscription back out of it.
     *
     * @param tenantId tenant; must not be null
     * @return updated subscription
     * @throws TenantBillingException if no subscription exists, or the current status cannot
     *                               expire
     */
    Subscription expire(String tenantId);

    // ── Invoice tracking ──────────────────────────────────────────────────────

    /**
     * Records an invoice, idempotently.
     *
     * <p>The {@code invoiceId} and a non-blank {@code externalRef} both act as idempotency keys:
     * replaying the same invoice returns the stored one instead of inserting a duplicate. An
     * already {@link InvoiceStatus#PAID} invoice is final — a stale
     * {@link InvoiceStatus#OPEN} copy is refused rather than reverting it.
     *
     * @param invoice invoice to store; must not be null
     * @return the stored invoice
     * @throws TenantBillingException on an idempotency-key conflict or an illegal rewrite
     */
    Invoice saveInvoice(Invoice invoice);

    /**
     * Settles an invoice: the monotonic transition to {@link InvoiceStatus#PAID}.
     *
     * <p>The default implementation throws {@link UnsupportedOperationException} so that
     * existing custom {@link TenantBillingService} implementations keep compiling; the framework
     * implementation overrides it with a guarded update
     * ({@code WHERE status <> 'PAID'}) that cannot revert a settled invoice.
     *
     * @param tenantId  tenant; must not be null
     * @param invoiceId invoice to settle; must not be null
     * @param paidAt    when the payment was recorded; {@code now} when null
     * @return the settled invoice
     * @throws TenantBillingException if the invoice does not exist or belongs to another tenant
     */
    default Invoice markInvoicePaid(String tenantId, String invoiceId, Instant paidAt) {
        throw new UnsupportedOperationException(
                "markInvoicePaid is not implemented by " + getClass().getName());
    }

    /**
     * Returns invoices for the tenant, newest first.
     *
     * @param tenantId tenant; must not be null
     * @param offset   zero-based start index
     * @param limit    max results
     * @return invoices list; never null
     */
    List<Invoice> findInvoices(String tenantId, int offset, int limit);

    /**
     * Counts invoices for the tenant.
     *
     * @param tenantId tenant; must not be null
     */
    long countInvoices(String tenantId);

    // ── Cleanup ───────────────────────────────────────────────────────────────

    /**
     * Removes all billing data for a tenant.
     *
     * @param tenantId tenant; must not be null
     */
    void deleteAll(String tenantId);
}
