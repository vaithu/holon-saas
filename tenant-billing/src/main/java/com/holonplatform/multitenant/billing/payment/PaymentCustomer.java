package com.holonplatform.multitenant.billing.payment;

import java.util.Objects;

/**
 * Provider-side customer reference.
 *
 * @param providerId  stable identifier of the gateway that issued the reference
 * @param customerRef opaque provider reference; only the gateway can interpret it
 */
public record PaymentCustomer(String providerId, String customerRef) {

    public PaymentCustomer {
        Objects.requireNonNull(providerId, "providerId must not be null");
        Objects.requireNonNull(customerRef, "customerRef must not be null");
        if (customerRef.isBlank()) {
            throw new IllegalArgumentException("customerRef must not be blank");
        }
    }
}
