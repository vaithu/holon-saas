package com.holonplatform.multitenant.billing.payment;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * Request to refund part or all of a settled charge.
 *
 * @param idempotencyKey    stable caller-chosen key for this refund
 * @param tenantId          tenant that owns the charge
 * @param providerChargeRef provider reference of the charge to refund
 * @param amount            amount to refund; must be strictly positive
 * @param currency          ISO 4217 currency code
 * @param reason            optional reason text
 */
public record RefundRequest(String idempotencyKey, String tenantId, String providerChargeRef,
        BigDecimal amount, String currency, String reason) {

    public RefundRequest {
        Objects.requireNonNull(idempotencyKey, "idempotencyKey must not be null");
        if (idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("idempotencyKey must not be blank");
        }
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(providerChargeRef, "providerChargeRef must not be null");
        if (providerChargeRef.isBlank()) {
            throw new IllegalArgumentException("providerChargeRef must not be blank");
        }
        Objects.requireNonNull(amount, "amount must not be null");
        if (amount.signum() <= 0) {
            throw new IllegalArgumentException("amount must be greater than zero");
        }
        Objects.requireNonNull(currency, "currency must not be null");
    }
}
