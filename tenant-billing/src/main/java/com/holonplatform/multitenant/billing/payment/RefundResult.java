package com.holonplatform.multitenant.billing.payment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * Result of a refund request.
 *
 * @param status            outcome; never null
 * @param providerRefundRef provider reference of the refund when created, otherwise null
 * @param amount            refunded amount echoed by the provider
 * @param currency          refunded currency echoed by the provider
 * @param failureCode       short failure code, null on success
 * @param message           human-readable detail, may be null
 * @param processedAt       when the gateway processed the refund, may be null
 */
public record RefundResult(RefundStatus status, String providerRefundRef, BigDecimal amount,
        String currency, String failureCode, String message, Instant processedAt) {

    public RefundResult {
        Objects.requireNonNull(status, "status must not be null");
    }

    public boolean isSettled() {
        return status.isSettled();
    }
}
