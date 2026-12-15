package com.holonplatform.multitenant.billing.payment;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * Request to charge a stored payment method.
 *
 * <p>{@code idempotencyKey} is mandatory: a gateway must return the original result when the
 * same key is submitted again so that a retried job or a replayed webhook cannot charge twice.
 *
 * @param idempotencyKey  stable key chosen by the caller (for invoices, the invoice id)
 * @param tenantId        tenant being charged
 * @param customerRef     provider customer reference
 * @param paymentMethodRef provider payment method reference
 * @param amount          amount to charge; must be strictly positive
 * @param currency        ISO 4217 currency code
 * @param description     human-readable description, may be null
 * @param invoiceId       local invoice id, may be null
 */
public record ChargeRequest(String idempotencyKey, String tenantId, String customerRef,
        String paymentMethodRef, BigDecimal amount, String currency, String description,
        String invoiceId) {

    public ChargeRequest {
        Objects.requireNonNull(idempotencyKey, "idempotencyKey must not be null");
        if (idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("idempotencyKey must not be blank");
        }
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(customerRef, "customerRef must not be null");
        Objects.requireNonNull(paymentMethodRef, "paymentMethodRef must not be null");
        Objects.requireNonNull(amount, "amount must not be null");
        if (amount.signum() <= 0) {
            throw new IllegalArgumentException("amount must be greater than zero");
        }
        Objects.requireNonNull(currency, "currency must not be null");
        if (currency.isBlank()) {
            throw new IllegalArgumentException("currency must not be blank");
        }
    }
}
