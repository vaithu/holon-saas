package com.holonplatform.multitenant.billing.payment;

import java.util.Objects;

/**
 * Provider-side payment method reference, returned by {@link PaymentGateway#attachPaymentMethod}.
 *
 * @param providerId          gateway identifier
 * @param customerRef         customer the method belongs to
 * @param paymentMethodRef    opaque provider reference used when charging
 * @param type                kind of payment method
 * @param last4               last four digits for display, may be null
 * @param expMonth            expiry month, 0 when unknown
 * @param expYear             expiry year, 0 when unknown
 */
public record PaymentMethod(String providerId, String customerRef, String paymentMethodRef,
        PaymentMethodType type, String last4, int expMonth, int expYear) {

    public PaymentMethod {
        Objects.requireNonNull(providerId, "providerId must not be null");
        Objects.requireNonNull(customerRef, "customerRef must not be null");
        Objects.requireNonNull(paymentMethodRef, "paymentMethodRef must not be null");
        if (paymentMethodRef.isBlank()) {
            throw new IllegalArgumentException("paymentMethodRef must not be blank");
        }
        Objects.requireNonNull(type, "type must not be null");
    }
}
