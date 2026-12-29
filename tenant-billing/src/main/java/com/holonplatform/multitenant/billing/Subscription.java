package com.holonplatform.multitenant.billing;

import com.holonplatform.multitenant.PlatformSchema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import com.holonplatform.multitenant.TenantPlan;

import java.time.Instant;
import java.util.Objects;

/**
 * Spring Data JPA entity representing a tenant's current subscription.
 *
 * <p>Instances are treated as immutable value objects by application code (mutator methods
 * such as {@link #withStatus(SubscriptionStatus)} return a new instance rather than modifying
 * the current one); persistence-related mutation is handled internally by JPA/Hibernate via
 * field access.
 */
@Entity(name = "subscription")
@Table(name = "tenant_billing_subscription", schema = PlatformSchema.MARKER, indexes = {
        @Index(name = "idx_tenant_billing_subscription_status", columnList = "STATUS")
})
public class Subscription {

    /** tenant this subscription belongs to; also the primary key (never null) */
    @Id
    @Column(name = "TENANT_ID", nullable = false, length = 100)
    private String tenantId;

    /** current plan (never null) */
    @Enumerated(EnumType.STRING)
    @Column(name = "PLAN", nullable = false, length = 50)
    private TenantPlan plan;

    /** subscription lifecycle status (never null) */
    @Enumerated(EnumType.STRING)
    @Column(name = "STATUS", nullable = false, length = 50)
    private SubscriptionStatus status;

    /** start of the current billing period (never null) */
    @Column(name = "PERIOD_START", nullable = false)
    private Instant periodStart;

    /** end of the current billing period; null for open-ended */
    @Column(name = "PERIOD_END")
    private Instant periodEnd;

    /** end of the trial period; null if not in trial */
    @Column(name = "TRIAL_END")
    private Instant trialEnd;

    /** when cancellation was requested; null if not cancelled */
    @Column(name = "CANCELLED_AT")
    private Instant cancelledAt;

    /** external billing system reference (e.g. Stripe subscription ID); nullable */
    @Column(name = "EXTERNAL_REF", length = 255)
    private String externalRef;

    /**
     * JPA-required no-arg constructor.
     *
     * <p>Must be {@code public} — Holon's JPA Datastore ({@code JpaSave}) instantiates
     * entities reflectively via {@code Class.newInstance()}, which performs a normal Java
     * access check; a {@code protected}/{@code private} constructor fails at runtime with
     * {@code IllegalAccessException}.
     */
    public Subscription() {
    }

    public Subscription(String tenantId, TenantPlan plan, SubscriptionStatus status, Instant periodStart,
            Instant periodEnd, Instant trialEnd, Instant cancelledAt, String externalRef) {
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
        this.plan = Objects.requireNonNull(plan, "plan must not be null");
        this.status = Objects.requireNonNull(status, "status must not be null");
        this.periodStart = Objects.requireNonNull(periodStart, "periodStart must not be null");
        this.periodEnd = periodEnd;
        this.trialEnd = trialEnd;
        this.cancelledAt = cancelledAt;
        this.externalRef = externalRef;
    }

    // ── Accessors ───────────────────────────────────────────────────────────────
    // Kept as record-style accessor methods (no "get" prefix) for backward
    // compatibility with existing usages across the codebase.

    public String tenantId()               { return tenantId; }
    public TenantPlan plan()               { return plan; }
    public SubscriptionStatus status()     { return status; }
    public Instant periodStart()           { return periodStart; }
    public Instant periodEnd()             { return periodEnd; }
    public Instant trialEnd()              { return trialEnd; }
    public Instant cancelledAt()           { return cancelledAt; }
    public String externalRef()            { return externalRef; }

    // ── JavaBean accessors ──────────────────────────────────────────────────────
    //
    // Required, not optional. Holon's BeanIntrospector builds an entity's PropertySet from
    // JavaBean conventions (java.beans.Introspector), which sees getXxx/setXxx and nothing
    // else — the record-style accessors above are invisible to it. Without these, the
    // introspected PropertySet for this class contains no persistable property at all, and
    // every Datastore read fails with "Null or empty selection" while every write persists
    // nothing. TenantDetails carries the same dual set of accessors for exactly this reason.
    //
    // The setters are equally load-bearing: Holon instantiates the entity through its no-arg
    // constructor and then writes each property, so a getter-only class would read as a set of
    // read-only properties and never be materialised.

    public String getTenantId()                        { return tenantId; }
    public void setTenantId(String tenantId)           { this.tenantId = tenantId; }

    public TenantPlan getPlan()                        { return plan; }
    public void setPlan(TenantPlan plan)               { this.plan = plan; }

    public SubscriptionStatus getStatus()              { return status; }
    public void setStatus(SubscriptionStatus status)   { this.status = status; }

    public Instant getPeriodStart()                    { return periodStart; }
    public void setPeriodStart(Instant periodStart)    { this.periodStart = periodStart; }

    public Instant getPeriodEnd()                      { return periodEnd; }
    public void setPeriodEnd(Instant periodEnd)        { this.periodEnd = periodEnd; }

    public Instant getTrialEnd()                       { return trialEnd; }
    public void setTrialEnd(Instant trialEnd)          { this.trialEnd = trialEnd; }

    public Instant getCancelledAt()                    { return cancelledAt; }
    public void setCancelledAt(Instant cancelledAt)    { this.cancelledAt = cancelledAt; }

    public String getExternalRef()                     { return externalRef; }
    public void setExternalRef(String externalRef)     { this.externalRef = externalRef; }

    /** Returns {@code true} if the subscription is in trial. */
    public boolean isTrialing() {
        return status == SubscriptionStatus.TRIALING
                && trialEnd != null && Instant.now().isBefore(trialEnd);
    }

    /** Returns {@code true} if paid access is currently allowed. */
    public boolean isAccessible() {
        return status.isAccessible();
    }

    /** Returns a copy with status changed. */
    public Subscription withStatus(SubscriptionStatus newStatus) {
        return new Subscription(tenantId, plan, newStatus, periodStart, periodEnd,
                trialEnd, cancelledAt, externalRef);
    }

    /**
     * Returns a copy with status changed and the cancellation timestamp set.
     *
     * @param newStatus    the new status; must not be null
     * @param newCancelledAt when the cancellation was requested; may be null for non-cancelled statuses
     * @return the updated copy
     */
    public Subscription withStatus(SubscriptionStatus newStatus, Instant newCancelledAt) {
        return new Subscription(tenantId, plan, newStatus, periodStart, periodEnd,
                trialEnd, newCancelledAt, externalRef);
    }

    /**
     * Returns a copy with the plan changed and the <em>current status preserved</em>.
     *
     * <p>Preserving the status is the point: a plan change must never turn a
     * {@link SubscriptionStatus#PAST_DUE} or {@link SubscriptionStatus#TRIALING} subscription
     * into an {@link SubscriptionStatus#ACTIVE} one — that would hand out paid access without a
     * payment. Use {@link #withPlan(TenantPlan, SubscriptionStatus)} when the status is meant
     * to change as well.
     *
     * @param newPlan the new plan; must not be null
     * @return the updated copy
     */
    public Subscription withPlan(TenantPlan newPlan) {
        return new Subscription(tenantId, newPlan, status, periodStart, periodEnd,
                trialEnd, cancelledAt, externalRef);
    }

    /**
     * Returns a copy with plan and status changed.
     *
     * @deprecated prefer {@link #withPlan(TenantPlan)} — forcing a status alongside a plan
     *             change is how cancelled and past-due subscriptions used to be resurrected.
     */
    @Deprecated
    public Subscription withPlan(TenantPlan newPlan, SubscriptionStatus newStatus) {
        return new Subscription(tenantId, newPlan, newStatus, periodStart, periodEnd,
                trialEnd, cancelledAt, externalRef);
    }

    /**
     * Returns a copy with a new billing period and status.
     *
     * <p>Used by renewal, which only moves the period forward after payment for the new period
     * has been confirmed: advancing the period speculatively would grant another paid cycle
     * without money.
     *
     * @param newPeriodStart start of the renewed period
     * @param newPeriodEnd   end of the renewed period
     * @param newStatus      status to write with the new period (normally {@link SubscriptionStatus#ACTIVE})
     * @return the updated copy
     */
    public Subscription withBillingPeriod(Instant newPeriodStart, Instant newPeriodEnd, SubscriptionStatus newStatus) {
        return new Subscription(tenantId, plan, newStatus, newPeriodStart, newPeriodEnd,
                trialEnd, cancelledAt, externalRef);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Subscription other)) return false;
        return Objects.equals(tenantId, other.tenantId)
                && plan == other.plan
                && status == other.status
                && Objects.equals(periodStart, other.periodStart)
                && Objects.equals(periodEnd, other.periodEnd)
                && Objects.equals(trialEnd, other.trialEnd)
                && Objects.equals(cancelledAt, other.cancelledAt)
                && Objects.equals(externalRef, other.externalRef);
    }

    @Override
    public int hashCode() {
        return Objects.hash(tenantId, plan, status, periodStart, periodEnd, trialEnd, cancelledAt, externalRef);
    }

    @Override
    public String toString() {
        return "Subscription[tenantId=" + tenantId + ", plan=" + plan + ", status=" + status
                + ", periodStart=" + periodStart + ", periodEnd=" + periodEnd + ", trialEnd=" + trialEnd
                + ", cancelledAt=" + cancelledAt + ", externalRef=" + externalRef + "]";
    }

    // ── Factory ───────────────────────────────────────────────────────────────

    public static Builder builder(String tenantId) {
        return new Builder(tenantId);
    }

    // ── Builder ────────────────────────────────────────────────────────────────

    public static final class Builder {

        private final String tenantId;
        private TenantPlan         plan        = TenantPlan.FREE;
        private SubscriptionStatus status      = SubscriptionStatus.ACTIVE;
        private Instant            periodStart = Instant.now();
        private Instant            periodEnd;
        private Instant            trialEnd;
        private Instant            cancelledAt;
        private String             externalRef;

        private Builder(String tenantId) {
            this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
        }

        public Builder plan(TenantPlan p)              { this.plan        = Objects.requireNonNull(p); return this; }
        public Builder status(SubscriptionStatus s)    { this.status      = Objects.requireNonNull(s); return this; }
        public Builder periodStart(Instant t)          { this.periodStart = Objects.requireNonNull(t); return this; }
        public Builder periodEnd(Instant t)            { this.periodEnd   = t; return this; }
        public Builder trialEnd(Instant t)             { this.trialEnd    = t; return this; }
        public Builder cancelledAt(Instant t)          { this.cancelledAt = t; return this; }
        public Builder externalRef(String r)           { this.externalRef = r; return this; }

        public Subscription build() {
            return new Subscription(tenantId, plan, status, periodStart, periodEnd,
                    trialEnd, cancelledAt, externalRef);
        }
    }
}

