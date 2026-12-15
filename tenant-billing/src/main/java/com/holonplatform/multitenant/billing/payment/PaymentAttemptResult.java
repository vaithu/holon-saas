package com.holonplatform.multitenant.billing.payment;

import java.util.Objects;

/**
 * Result of {@link PaymentCollectionService#payInvoice(String, String, String)}.
 *
 * @param outcome          outcome; never null
 * @param invoiceId        invoice the attempt was for
 * @param providerChargeRef gateway charge reference when one was returned, otherwise null
 * @param message          human-readable detail; never null
 */
public record PaymentAttemptResult(PaymentAttemptOutcome outcome, String invoiceId,
        String providerChargeRef, String message) {

    public PaymentAttemptResult {
        Objects.requireNonNull(outcome, "outcome must not be null");
        Objects.requireNonNull(message, "message must not be null");
    }

    public boolean isPaid() {
        return outcome.isPaid();
    }
}
