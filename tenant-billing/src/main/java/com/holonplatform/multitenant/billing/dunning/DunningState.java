package com.holonplatform.multitenant.billing.dunning;

/**
 * State machine for recovering an unpaid tenant.
 *
 * <pre>
 *  RETRYING ─┬─▶ GRACE ─▶ SUSPENDED
 *            │      │          │
 *            └──────┴──────────┴─▶ RECOVERED
 * </pre>
 *
 * <p>The path is deliberately one-way with respect to time until payment succeeds:
 * <ul>
 *   <li>{@link #RETRYING} — payment failed, retries remain on the policy's retry schedule.
 *       The subscription is {@code PAST_DUE} and still accessible for the bounded dunning
 *       window.</li>
 *   <li>{@link #GRACE} — the retry schedule is exhausted; a fixed grace period runs before
 *       access is cut. Still {@code PAST_DUE}.</li>
 *   <li>{@link #SUSPENDED} — grace expired: the subscription is expired and a
 *       {@code TenantSubscriptionSuspendedEvent} is published. This is the point at which the
 *       tenant no longer keeps a plan it has not paid for.</li>
 *   <li>{@link #RECOVERED} — payment succeeded at any point before suspension (or afterwards,
 *       via a later payment); the dunning case is closed. A later payment failure for the same
 *       tenant restarts the row in {@link #RETRYING} (or {@link #GRACE} if no retries are
 *       configured) rather than inserting a second row.</li>
 * </ul>
 */
public enum DunningState {

    RETRYING,

    GRACE,

    SUSPENDED,

    RECOVERED;

    /** Returns {@code true} while the dunning case is still open and unpaid. */
    public boolean isOpen() {
        return this == RETRYING || this == GRACE;
    }

    /** Returns {@code true} if this state is terminal for the current dunning case. */
    public boolean isTerminal() {
        return this == RECOVERED;
    }

    /**
     * Returns {@code true} if a dunning case in this state may move to {@code target}.
     * Same-state transitions are permitted no-ops.
     */
    public boolean canTransitionTo(DunningState target) {
        if (target == null) {
            return false;
        }
        if (this == target) {
            return true;
        }
        return switch (this) {
            case RETRYING -> target == GRACE || target == RECOVERED;
            case GRACE -> target == SUSPENDED || target == RECOVERED;
            case SUSPENDED -> target == RECOVERED;
            // RECOVERED closes this case. The single per-tenant dunning row may be reused for a
            // new failure, which restarts the schedule (RETRYING, or GRACE when no retries are
            // configured); it may never jump straight to SUSPENDED without its own schedule.
            case RECOVERED -> target == RETRYING || target == GRACE;
        };
    }
}
