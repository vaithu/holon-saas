package com.holonplatform.multitenant.billing.event;

import com.holonplatform.multitenant.TenantPlan;

import org.springframework.context.ApplicationEvent;

import java.time.Instant;
import java.util.Objects;

/**
 * Published after commit when dunning exhausts its retries and grace period and the tenant's
 * subscription is suspended (expired) for non-payment.
 *
 * <p>This is the framework's suspension <em>signal</em>: the billing module expires the
 * subscription (so {@code SubscriptionStatus#isAccessible()} becomes {@code false}) and
 * publishes this event so the tenant registry or an application listener can also cut access
 * (for example set {@code TenantStatus.SUSPENDED}), which is outside billing's ownership.
 * Emitted after commit, so a rolled back suspension never signals.
 */
public class TenantSubscriptionSuspendedEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    private final String tenantId;
    private final TenantPlan plan;
    private final String invoiceId;
    private final Instant suspendedAt;

    public TenantSubscriptionSuspendedEvent(Object source, String tenantId, TenantPlan plan,
            String invoiceId, Instant suspendedAt) {
        super(source);
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
        this.plan = plan;
        this.invoiceId = invoiceId;
        this.suspendedAt = Objects.requireNonNull(suspendedAt, "suspendedAt must not be null");
    }

    public String getTenantId() {
        return tenantId;
    }

    /** The plan the tenant was on when suspended; may be null if the subscription was unknown. */
    public TenantPlan getPlan() {
        return plan;
    }

    /** The unpaid invoice that triggered suspension; may be null. */
    public String getInvoiceId() {
        return invoiceId;
    }

    public Instant getSuspendedAt() {
        return suspendedAt;
    }
}
