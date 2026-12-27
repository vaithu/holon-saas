package com.holonplatform.multitenant.billing;

/**
 * Lifecycle of a recorded refund.
 *
 * <p>The vocabulary is the gateway's own ({@code SUCCEEDED}, {@code FAILED}, {@code PENDING},
 * {@code UNKNOWN}) plus {@link #REQUESTED}, the state a refund is written in before the gateway
 * has answered.
 *
 * <h2>What counts against what can still be refunded</h2>
 * <p>Only a {@link #FAILED} refund releases its amount: a request that is still open, pending or
 * unknown may have moved money, and treating it as free would let a second refund of the same
 * money through. An operator who wants to retry a failed refund can; an operator facing an
 * {@code UNKNOWN} one has to reconcile it with the provider first.
 */
public enum PaymentRefundStatus {

    /** Written before the gateway was called; the answer has not arrived yet. */
    REQUESTED,

    /** The gateway confirmed the refund. */
    SUCCEEDED,

    /** The gateway refused the refund; nothing was returned. */
    FAILED,

    /** The gateway accepted the refund and has not settled it yet. */
    PENDING,

    /** The gateway could not say what happened; the money may or may not have moved. */
    UNKNOWN;

    /** Whether the refund is confirmed. */
    public boolean isSettled() {
        return this == SUCCEEDED;
    }

    /** Whether this refund still holds its amount against the refundable balance. */
    public boolean reservesAmount() {
        return this != FAILED;
    }
}
