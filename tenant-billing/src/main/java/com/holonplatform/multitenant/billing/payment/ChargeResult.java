package com.holonplatform.multitenant.billing.payment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * Result of a charge attempt.
 *
 * <p>{@code amount} and {@code currency} echo what the gateway says it charged. A caller must
 * compare them with the invoice it asked to pay before settling anything: a provider response
 * that says "succeeded" for a different amount or currency is not a payment of this invoice.
 *
 * @param status            outcome; never null
 * @param providerChargeRef provider charge reference when one was created, otherwise null
 * @param amount            charged amount reported by the provider, may be null for an unknown outcome
 * @param currency          charged currency reported by the provider, may be null
 * @param failureCode       short machine-readable failure code, null on success
 * @param message           human-readable detail, may be null
 * @param processedAt       when the gateway processed the attempt, null if unknown
 */
public record ChargeResult(ChargeStatus status, String providerChargeRef, BigDecimal amount,
        String currency, String failureCode, String message, Instant processedAt) {

    public ChargeResult {
        Objects.requireNonNull(status, "status must not be null");
    }

    /** Returns {@code true} only for a confirmed success. */
    public boolean isSettled() {
        return status.isSettled();
    }
}
