package com.holonplatform.multitenant.billing;

/**
 * Status of a tenant subscription.
 *
 * <h2>State machine</h2>
 * <p>Subscription status is not a free-form field: it moves through an explicit, one-way
 * lifecycle. {@link #canTransitionTo(SubscriptionStatus)} is the authoritative table — the
 * service refuses any transition it rejects, instead of silently forcing a status.
 *
 * <pre>
 *  TRIALING ─┬─▶ ACTIVE ─┬─▶ PAST_DUE ─┐
 *            │           │             ├─▶ CANCELLED ─▶ EXPIRED
 *            ├─▶ PAST_DUE └─────────────┘        ▲
 *            └────────────────────────────────────┘
 * </pre>
 *
 * <p>Two properties matter for billing integrity:
 * <ul>
 *   <li>{@link #CANCELLED} has access until the end of the paid period, but it can no longer
 *       become {@link #ACTIVE} — resurrecting a cancelled subscription by "changing its plan"
 *       would grant paid features without a new subscription. A returning customer gets a new
 *       subscription row ({@code TenantBillingService.save} on a tenant that has none), or the
 *       cancellation is simply allowed to run to {@link #EXPIRED}.</li>
 *   <li>{@link #EXPIRED} is terminal. Nothing resurrects it, and
 *       {@link #isAccessible()} is {@code false}, which is what the feature and quota checks
 *       ultimately read.</li>
 * </ul>
 */
public enum SubscriptionStatus {

    /** Trial period is active. */
    TRIALING,

    /** Active, paid subscription. */
    ACTIVE,

    /** Payment is past due; grace period may apply. */
    PAST_DUE,

    /**
     * Subscription has been cancelled by the tenant owner.
     * Access continues until the period end date.
     */
    CANCELLED,

    /**
     * Subscription has expired (trial expired or cancellation period ended).
     * Tenant may still log in but features are restricted to the FREE plan defaults.
     */
    EXPIRED;

    /** Returns {@code true} if the subscription grants full feature access. */
    public boolean isAccessible() {
        return this == TRIALING || this == ACTIVE || this == PAST_DUE || this == CANCELLED;
    }

    /**
     * Returns {@code true} if this status is the end of the line: no further transition is
     * possible and the subscription no longer grants access.
     */
    public boolean isTerminal() {
        return this == EXPIRED;
    }

    /**
     * Returns {@code true} if a subscription in this status may move to {@code target}.
     *
     * <p>A transition to the same status is always allowed (it is an idempotent no-op), and a
     * {@code null} target is always rejected.
     *
     * @param target the desired status; {@code null} is rejected
     * @return {@code true} if the transition is permitted
     */
    public boolean canTransitionTo(SubscriptionStatus target) {
        if (target == null) {
            return false;
        }
        if (this == target) {
            return true;
        }
        return switch (this) {
            case TRIALING -> target == ACTIVE || target == PAST_DUE
                    || target == CANCELLED || target == EXPIRED;
            case ACTIVE -> target == PAST_DUE || target == CANCELLED || target == EXPIRED;
            case PAST_DUE -> target == ACTIVE || target == CANCELLED || target == EXPIRED;
            // Cancelled means "no renewal"; it may still run out, but it is never resurrected.
            case CANCELLED -> target == EXPIRED;
            case EXPIRED -> false;
        };
    }

    /**
     * Returns {@code true} if the plan of a subscription in this status may be changed.
     *
     * <p>Allowed while the subscription is still live ({@link #TRIALING}, {@link #ACTIVE},
     * {@link #PAST_DUE}). A {@link #CANCELLED} or {@link #EXPIRED} subscription cannot be
     * moved to another plan: that would be a resurrection, not a plan change.
     */
    public boolean canChangePlan() {
        return this == TRIALING || this == ACTIVE || this == PAST_DUE;
    }
}
