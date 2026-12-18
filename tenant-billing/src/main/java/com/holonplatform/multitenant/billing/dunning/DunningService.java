package com.holonplatform.multitenant.billing.dunning;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.billing.DunningRecord;
import com.holonplatform.multitenant.billing.Subscription;
import com.holonplatform.multitenant.billing.SubscriptionStatus;
import com.holonplatform.multitenant.billing.TenantBillingException;
import com.holonplatform.multitenant.billing.TenantBillingService;
import com.holonplatform.multitenant.billing.event.TenantSubscriptionSuspendedEvent;
import com.holonplatform.multitenant.billing.internal.DunningRecordDatastoreHelper;
import com.holonplatform.multitenant.billing.payment.PaymentAttemptOutcome;
import com.holonplatform.multitenant.billing.payment.PaymentAttemptResult;
import com.holonplatform.multitenant.billing.payment.PaymentCollectionService;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;
import com.holonplatform.multitenant.TenantPlan;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Dunning state machine: payment failed → retry schedule → grace period → suspension signal.
 *
 * <h2>Why a state machine and not "just retry forever"</h2>
 * <p>A tenant on a paid plan without paying is either being retried within a bounded window or
 * must lose access. This service enforces that boundary:
 * <ul>
 *   <li>the first failure marks the subscription {@code PAST_DUE} (still accessible) and
 *       records a dunning case;</li>
 *   <li>{@link #processDueForTenant(String, Instant)} advances a retry when it comes due and,
 *       when the retry succeeds, resolves the case and reactivates the subscription;</li>
 *   <li>when the retry schedule is exhausted the case enters {@code GRACE} until
 *       {@code graceEndsAt};</li>
 *   <li>when grace expires the case becomes {@code SUSPENDED}, the subscription is expired and
 *       {@link TenantSubscriptionSuspendedEvent} is published after commit.</li>
 * </ul>
 *
 * <h2>Payment outcomes</h2>
 * <p>Only {@link PaymentAttemptOutcome#SETTLED} or {@link PaymentAttemptOutcome#ALREADY_PAID}
 * resolves a case. {@code DECLINED}, {@code PENDING}, {@code UNKNOWN}, {@code NOT_CONFIGURED} and
 * {@code VERIFICATION_FAILED} all advance the schedule towards suspension — an unknown provider
 * response is never treated as payment.
 *
 * <h2>Authorization</h2>
 * <p>The mutating operations ({@link #onPaymentFailed}, {@link #onPaymentSucceeded},
 * {@link #processDueForTenant}) carry {@code @RequiresPermission({"BILLING_MANAGE", "ADMIN"})}:
 * opening/advancing a dunning case changes the subscription's billing state and can suspend the
 * tenant, so a plain member must not be able to trigger or resolve it. The webhook handler and the
 * scheduled dunning job have no human principal and therefore call these methods inside
 * {@link com.holonplatform.multitenant.permissions.SystemPermissionContext}.</p>
 *
 * <h2>Transactions</h2>
 * <p>When a {@link TransactionTemplate} is supplied every public operation runs inside it. The
 * caller must bind the tenant ({@code TenantContextTemplate}) <em>before</em> calling so the
 * transaction acquires a connection for the tenant schema; this service validates
 * {@link TenantContext#requireMatchingTenant(String)} but never switches tenant or platform
 * scope itself.
 */
public class DunningService {

    private static final Logger log = LoggerFactory.getLogger(DunningService.class);

    private static final int MAX_REASON_LENGTH = 255;

    private final DunningRecordDatastoreHelper dunningHelper;
    private final TenantBillingService billingService;
    private final DunningPolicy policy;
    /** {@code null} when no payment collection is configured — retries are recorded as failures. */
    private final PaymentCollectionService paymentCollectionService;
    /** {@code null} suppresses suspension events (unit tests only); auto-config supplies one. */
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate transactionTemplate;

    public DunningService(DunningRecordDatastoreHelper dunningHelper, TenantBillingService billingService,
            DunningPolicy policy, PaymentCollectionService paymentCollectionService,
            ApplicationEventPublisher eventPublisher, TransactionTemplate transactionTemplate) {
        this.dunningHelper = Objects.requireNonNull(dunningHelper, "dunningHelper must not be null");
        this.billingService = Objects.requireNonNull(billingService, "billingService must not be null");
        this.policy = Objects.requireNonNull(policy, "policy must not be null");
        this.paymentCollectionService = paymentCollectionService;
        this.eventPublisher = eventPublisher;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * Records that payment for an invoice failed and opens or advances the tenant's dunning case.
     *
     * <p>Idempotent for the same invoice while a case is open. A failure for a different invoice
     * while a case is open adopts the new invoice id without resetting the existing retry
     * schedule. A tenant already {@code SUSPENDED} stays suspended.
     *
     * @param tenantId  tenant; must not be null
     * @param invoiceId failed invoice, may be null when billing could not raise one (for example
     *                  no plan price configured — the case still runs to suspension)
     * @param failedAt  when the failure occurred; must not be null
     * @return the dunning record; never null
     */
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public DunningRecord onPaymentFailed(String tenantId, String invoiceId, Instant failedAt) {
        requireTenant(tenantId);
        Objects.requireNonNull(failedAt, "failedAt must not be null");
        return inTransaction(() -> handlePaymentFailed(tenantId, invoiceId, failedAt));
    }

    private DunningRecord handlePaymentFailed(String tenantId, String invoiceId, Instant failedAt) {
        markSubscriptionPastDue(tenantId);
        Instant now = Instant.now();
        Optional<DunningRecord> existingOpt = dunningHelper.findByTenantId(tenantId);
        if (existingOpt.isPresent()) {
            DunningRecord existing = existingOpt.get();
            if (existing.state() == DunningState.SUSPENDED) {
                log.warn("Tenant '{}' is already suspended in dunning; ignoring failure for invoice '{}'",
                        tenantId, invoiceId);
                return existing;
            }
            if (existing.state().isOpen()) {
                if (Objects.equals(existing.invoiceId(), invoiceId)) {
                    return existing; // idempotent replay
                }
                DunningRecord adopted = existing.withInvoiceId(invoiceId, now);
                applyTransition(existing, adopted, "invoice adoption");
                log.info("Dunning case for tenant '{}' now tracks invoice '{}' (was '{}')",
                        tenantId, invoiceId, existing.invoiceId());
                return adopted;
            }
            // RECOVERED: start a new case in the same row. The retry schedule restarts because a
            // new failure is a new debt, but the state machine still guards the write with CAS.
            DunningRecord renewed = buildInitial(tenantId, invoiceId, failedAt, now);
            applyTransition(existing, renewed, "dunning restart");
            log.info("Started new dunning case for tenant '{}' for invoice '{}'", tenantId, invoiceId);
            return renewed;
        }
        DunningRecord fresh = buildInitial(tenantId, invoiceId, failedAt, now);
        dunningHelper.insert(fresh);
        log.info("Started dunning for tenant '{}' after payment failure for invoice '{}' (next action {})",
                tenantId, invoiceId, fresh.nextActionAt());
        return fresh;
    }

    private DunningRecord buildInitial(String tenantId, String invoiceId, Instant failedAt, Instant now) {
        List<Duration> schedule = policy.retrySchedule();
        if (schedule.isEmpty()) {
            Instant graceEndsAt = failedAt.plus(policy.gracePeriod());
            return new DunningRecord(tenantId, invoiceId, DunningState.GRACE, 1, graceEndsAt,
                    graceEndsAt, failedAt, now, null, null, "payment failed");
        }
        Instant nextAttemptAt = failedAt.plus(schedule.get(0));
        return new DunningRecord(tenantId, invoiceId, DunningState.RETRYING, 1, nextAttemptAt,
                null, failedAt, now, null, null, "payment failed");
    }

    /**
     * Resolves the tenant's dunning case because payment succeeded, and reactivates a
     * {@code PAST_DUE} subscription.
     *
     * <p>If the case is for a different invoice the call is a no-op for the case (an unrelated
     * payment does not clear the debt being dunned). A terminal {@code RECOVERED} case is
     * returned unchanged.
     *
     * @param tenantId  tenant; must not be null
     * @param invoiceId the invoice that was paid, may be null
     * @param paidAt    when payment succeeded; must not be null
     * @return the resolved record, or empty when the tenant had no dunning case
     */
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public Optional<DunningRecord> onPaymentSucceeded(String tenantId, String invoiceId, Instant paidAt) {
        requireTenant(tenantId);
        Objects.requireNonNull(paidAt, "paidAt must not be null");
        return inTransaction(() -> resolve(tenantId, invoiceId, paidAt));
    }

    private Optional<DunningRecord> resolve(String tenantId, String invoiceId, Instant paidAt) {
        Optional<DunningRecord> found = dunningHelper.findByTenantId(tenantId);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        DunningRecord current = found.get();
        if (current.state() == DunningState.RECOVERED) {
            return Optional.of(current);
        }
        if (current.invoiceId() != null && invoiceId != null
                && !current.invoiceId().equals(invoiceId)) {
            log.debug("Ignoring payment for invoice '{}' while dunning for tenant '{}' tracks invoice '{}'",
                    invoiceId, tenantId, current.invoiceId());
            return Optional.of(current);
        }
        DunningRecord resolved = current.withResolved(paidAt);
        applyTransition(current, resolved, "resolution");
        reactivateSubscription(tenantId);
        log.info("Dunning resolved for tenant '{}' after payment of invoice '{}'", tenantId, invoiceId);
        return Optional.of(resolved);
    }

    /**
     * Advances due dunning work for one tenant at the given instant: performs a due payment
     * retry, or suspends the tenant when grace has expired.
     *
     * <p>Called by the scheduled dunning job with the tenant bound. Returns the records that
     * changed, empty when nothing was due.
     *
     * @param tenantId tenant; must not be null
     * @param now      logical time; must not be null
     * @return changed dunning records; never null
     */
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public List<DunningRecord> processDueForTenant(String tenantId, Instant now) {
        requireTenant(tenantId);
        Objects.requireNonNull(now, "now must not be null");
        return inTransaction(() -> processDueInternal(tenantId, now));
    }

    private List<DunningRecord> processDueInternal(String tenantId, Instant now) {
        Optional<DunningRecord> found = dunningHelper.findByTenantId(tenantId);
        if (found.isEmpty()) {
            return List.of();
        }
        DunningRecord current = found.get();
        if (current.state() == DunningState.RETRYING && current.nextActionAt() != null
                && !now.isBefore(current.nextActionAt())) {
            return List.of(advanceRetry(current, now));
        }
        if (current.state() == DunningState.GRACE && current.graceEndsAt() != null
                && !now.isBefore(current.graceEndsAt())) {
            return List.of(suspend(current, now));
        }
        return List.of();
    }

    private DunningRecord advanceRetry(DunningRecord current, Instant now) {
        String reason = "payment retry was not attempted";
        if (current.invoiceId() != null && paymentCollectionService != null) {
            try {
                PaymentAttemptResult result = paymentCollectionService.payInvoice(current.tenantId(),
                        current.invoiceId(), "invoice:" + current.invoiceId());
                if (result != null && result.outcome() != null) {
                    if (result.outcome().isPaid()) {
                        resolve(current.tenantId(), current.invoiceId(), now);
                        return dunningHelper.findByTenantId(current.tenantId()).orElse(current);
                    }
                    reason = result.outcome().name()
                            + (result.message() != null ? ": " + result.message() : "");
                } else {
                    reason = "payment collection returned no result";
                }
            } catch (RuntimeException ex) {
                reason = "payment retry failed: " + ex.getMessage();
                log.warn("Dunning retry for tenant '{}' failed: {}", current.tenantId(), ex.getMessage());
            }
        } else if (current.invoiceId() == null) {
            reason = "no invoice to retry";
        } else {
            reason = "no payment collection configured";
        }

        int nextAttempts = current.attempts() + 1;
        int configuredRetries = policy.retrySchedule().size();
        DunningRecord desired;
        if (nextAttempts <= configuredRetries) {
            Duration offset = policy.retrySchedule().get(nextAttempts - 1);
            desired = current.withRetry(nextAttempts, now.plus(offset), truncate(reason), now);
        } else {
            Instant graceEndsAt = now.plus(policy.gracePeriod());
            desired = current.withGrace(nextAttempts, graceEndsAt, truncate(reason), now);
            log.info("Tenant '{}' entered dunning grace period until {}", current.tenantId(), graceEndsAt);
        }
        applyTransition(current, desired, "retry advancement");
        return desired;
    }

    private DunningRecord suspend(DunningRecord current, Instant now) {
        DunningRecord desired = current.withSuspended(now);
        applyTransition(current, desired, "suspension");

        TenantPlan plan = null;
        Optional<Subscription> subscription = billingService.findByTenant(current.tenantId());
        if (subscription.isPresent()) {
            plan = subscription.get().plan();
            if (subscription.get().status() != SubscriptionStatus.EXPIRED) {
                billingService.expire(current.tenantId());
            }
        }
        TenantSubscriptionSuspendedEvent event = new TenantSubscriptionSuspendedEvent(this,
                current.tenantId(), plan, current.invoiceId(), now);
        publishAfterCommit(event);
        log.warn("Suspended tenant '{}' after dunning grace expired (invoice '{}')",
                current.tenantId(), current.invoiceId());
        return desired;
    }

    /**
     * Returns the tenant's current dunning case, if any.
     */
    public Optional<DunningRecord> findByTenant(String tenantId) {
        requireTenant(tenantId);
        return dunningHelper.findByTenantId(tenantId);
    }

    // ── Internals ──────────────────────────────────────────────────────────────

    private void applyTransition(DunningRecord current, DunningRecord desired, String operation) {
        if (!current.state().canTransitionTo(desired.state())) {
            throw new TenantBillingException(current.tenantId(),
                    "Illegal dunning transition " + current.state() + " -> " + desired.state()
                            + " during " + operation);
        }
        long affected = dunningHelper.transition(current, desired);
        if (affected == 0) {
            throw new TenantBillingException(current.tenantId(),
                    "Concurrent modification detected during " + operation + " for tenant '"
                            + current.tenantId() + "': reload the dunning case and retry");
        }
    }

    private void markSubscriptionPastDue(String tenantId) {
        Optional<Subscription> subscription = billingService.findByTenant(tenantId);
        if (subscription.isPresent()) {
            SubscriptionStatus status = subscription.get().status();
            if (status != SubscriptionStatus.PAST_DUE && status.canTransitionTo(SubscriptionStatus.PAST_DUE)) {
                billingService.markPastDue(tenantId);
            }
        }
    }

    private void reactivateSubscription(String tenantId) {
        Optional<Subscription> subscription = billingService.findByTenant(tenantId);
        if (subscription.isPresent() && subscription.get().status() == SubscriptionStatus.PAST_DUE) {
            billingService.reactivate(tenantId);
        }
    }

    private void publishAfterCommit(TenantSubscriptionSuspendedEvent event) {
        if (eventPublisher == null) {
            return;
        }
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

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= MAX_REASON_LENGTH ? value : value.substring(0, MAX_REASON_LENGTH);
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
}
