package com.holonplatform.multitenant.billing.payment;

/**
 * Outcome of a refund request. Only {@link #SUCCEEDED} is a confirmed refund; {@link #UNKNOWN}
 * must be treated as "maybe refunded" and reconciled rather than retried blindly without the
 * same idempotency key.
 */
public enum RefundStatus {

    SUCCEEDED,

    FAILED,

    PENDING,

    UNKNOWN;

    public boolean isSettled() {
        return this == SUCCEEDED;
    }
}
