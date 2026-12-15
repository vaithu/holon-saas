package com.holonplatform.multitenant.billing.payment;

/**
 * Outcome of an attempt to pay a local invoice.
 *
 * <p>Only {@link #SETTLED} and {@link #ALREADY_PAID} mean the invoice is paid. {@link #UNKNOWN}
 * and {@link #PENDING} are explicitly <em>not</em> paid: a payment gateway that did not confirm
 * a charge can never cause an invoice to be marked paid.
 */
public enum PaymentAttemptOutcome {

    /** Charge succeeded, verified against the invoice, and the invoice was marked paid. */
    SETTLED,

    /** Invoice was already paid; no charge was attempted. */
    ALREADY_PAID,

    /** Gateway declined the charge. */
    DECLINED,

    /** Gateway accepted the charge for asynchronous processing; not yet paid. */
    PENDING,

    /** Gateway outcome unknown (timeout/ambiguous response/exception); not paid. */
    UNKNOWN,

    /** No gateway, payment profile or payment method configured; no charge attempted. */
    NOT_CONFIGURED,

    /** Gateway reported success but the amount/currency/reference did not match the invoice. */
    VERIFICATION_FAILED,

    /** Invoice amount is negative (a credit) and cannot be charged. */
    NOT_CHARGEABLE;

    /** Returns {@code true} only when the invoice is (now) paid. */
    public boolean isPaid() {
        return this == SETTLED || this == ALREADY_PAID;
    }
}
