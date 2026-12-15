package com.holonplatform.multitenant.billing.payment;

/**
 * Outcome of a charge attempt as reported by a payment gateway.
 *
 * <p>Only {@link #SUCCEEDED} is a confirmed payment. {@link #PENDING} may later succeed,
 * {@link #DECLINED} is a captured refusal, and {@link #UNKNOWN} means the gateway could not say
 * what happened (timeout, ambiguous response). A caller must treat {@code UNKNOWN} as "not paid"
 * and retry with the same idempotency key rather than assuming success.
 */
public enum ChargeStatus {

    SUCCEEDED,

    DECLINED,

    PENDING,

    UNKNOWN;

    /** Returns {@code true} only for a confirmed, settled charge. */
    public boolean isSettled() {
        return this == SUCCEEDED;
    }
}
