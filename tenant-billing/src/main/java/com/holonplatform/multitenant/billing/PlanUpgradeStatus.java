package com.holonplatform.multitenant.billing;

/**
 * How far a plan upgrade bought through the checkout has got.
 *
 * <p>Two states only, because the checkout has exactly two honest positions: the tenant has been
 * invoiced and has not paid yet ({@link #PENDING}), or the payment was verified and the plan was
 * switched ({@link #APPLIED}). A failure is not a state: the upgrade stays {@code PENDING} and is
 * retried, so an operator can see an upgrade that is waiting rather than one that silently
 * disappeared.
 */
public enum PlanUpgradeStatus {

    /** The invoice was raised and the plan has not changed yet. */
    PENDING,

    /** The invoice was paid and the plan was switched. Terminal. */
    APPLIED;

    /** Whether this status can still move to {@link #APPLIED}. */
    public boolean isPending() {
        return this == PENDING;
    }
}
