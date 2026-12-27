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

    /**
     * Marks a live subscription as {@link SubscriptionStatus#PAST_DUE} after a failed payment.
     *
     * <p>Additive default method so existing custom implementations keep compiling; the
     * framework implementation validates the transition and writes it with a compare-and-set.
     * Idempotent when already {@code PAST_DUE}. A {@code CANCELLED} or {@code EXPIRED}
     * subscription is refused — dunning must not resurrect a subscription that has ended.
     *
     * @param tenantId tenant; must not be null
     * @return updated subscription
     * @throws TenantBillingException if no subscription exists or the transition is not allowed
     */
    default Subscription markPastDue(String tenantId) {
        throw new UnsupportedOperationException(
                "markPastDue is not implemented by " + getClass().getName());
    }

    /**
     * Returns a {@link SubscriptionStatus#PAST_DUE} (or {@link SubscriptionStatus#TRIALING})
     * subscription to {@link SubscriptionStatus#ACTIVE} after payment succeeds.
     *
     * <p>Additive default method; see {@link #markPastDue(String)}. A {@code CANCELLED} or
     * {@code EXPIRED} subscription is refused.
     *
     * @param tenantId tenant; must not be null
     * @return updated subscription
     * @throws TenantBillingException if no subscription exists or the transition is not allowed
     */
    default Subscription reactivate(String tenantId) {
        throw new UnsupportedOperationException(
                "reactivate is not implemented by " + getClass().getName());
    }

    /**
     * Moves a live subscription's billing period forward and activates it.
     *
     * <p>Additive default method. Called by renewal only after the renewed period is paid (or an
     * invoice for it is already settled). The current {@code periodEnd} is part of the
     * compare-and-set guard so a concurrent change is detected rather than overwritten.
     *
     * @param tenantId      tenant; must not be null
     * @param newPeriodStart new period start; must not be null
     * @param newPeriodEnd   new period end; must not be null and after the start
     * @return updated subscription
     * @throws TenantBillingException if no subscription exists, the status cannot become
     *                               {@code ACTIVE}, or the row changed concurrently
     */
    default Subscription renewPeriod(String tenantId, Instant newPeriodStart, Instant newPeriodEnd) {
        throw new UnsupportedOperationException(
                "renewPeriod is not implemented by " + getClass().getName());
    }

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
     * Settles an invoice and records which provider charge settled it.
     *
     * <p>Additive default method: it delegates to {@link #markInvoicePaid(String, String, Instant)},
     * so an existing custom implementation keeps compiling and behaving exactly as before. The
     * framework implementation overrides it and publishes a
     * {@link com.holonplatform.multitenant.billing.event.InvoicePaidEvent} after commit, carrying
     * the charge reference; the event is what applies a pending plan upgrade and issues the
     * receipt, whichever path settled the invoice.
     *
     * @param tenantId          tenant; must not be null
     * @param invoiceId         invoice to settle; must not be null
     * @param paidAt            when the payment was recorded; {@code now} when null
     * @param providerChargeRef the gateway's charge reference, or null when no charge was made
     * @return the settled invoice
     * @throws TenantBillingException if the invoice does not exist or belongs to another tenant
     */
    default Invoice markInvoicePaid(String tenantId, String invoiceId, Instant paidAt, String providerChargeRef) {
        return markInvoicePaid(tenantId, invoiceId, paidAt);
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

    /**
     * Reads one invoice of one tenant.
     *
     * <p>Additive default method: it throws so that an existing custom implementation keeps
     * compiling, and the framework implementation overrides it. An invoice that belongs to another
     * tenant is answered as absent rather than refused - this is a read, and a caller asking for
     * another tenant's invoice simply has no such invoice.
     *
     * @param tenantId  tenant; must not be null
     * @param invoiceId the invoice; must not be null
     * @return the invoice, or empty when the tenant has no invoice with that id
     */
    default Optional<Invoice> findInvoice(String tenantId, String invoiceId) {
        throw new UnsupportedOperationException(
                "findInvoice is not implemented by " + getClass().getName());
    }

    // ── Cleanup ───────────────────────────────────────────────────────────────

    /**
     * Removes all billing data for a tenant.
     *
     * @param tenantId tenant; must not be null
     */
    void deleteAll(String tenantId);
}
