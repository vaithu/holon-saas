package com.holonplatform.multitenant.billing.payment;

import java.util.Objects;

/**
 * Request to attach a payment method to a provider-side customer.
 *
 * <p>{@code providerPaymentMethodToken} is an opaque token produced by the payment provider's
 * client-side tokenisation (for cards, a token — never a raw PAN). The framework never sees or
 * stores card numbers.
 *
 * @param customerRef                 provider customer reference
 * @param providerPaymentMethodToken  provider token representing the payment instrument
 * @param type                        kind of payment method
 * @param last4                       last four digits, display only, may be null
 * @param expMonth                    expiry month (1-12), 0 when unknown
 * @param expYear                     expiry year, 0 when unknown
 */
public record AttachPaymentMethodRequest(String customerRef, String providerPaymentMethodToken,
        PaymentMethodType type, String last4, int expMonth, int expYear) {

    public AttachPaymentMethodRequest {
        Objects.requireNonNull(customerRef, "customerRef must not be null");
        Objects.requireNonNull(providerPaymentMethodToken, "providerPaymentMethodToken must not be null");
        if (providerPaymentMethodToken.isBlank()) {
            throw new IllegalArgumentException("providerPaymentMethodToken must not be blank");
        }
        Objects.requireNonNull(type, "type must not be null");
        if (expMonth < 0 || expMonth > 12) {
            throw new IllegalArgumentException("expMonth must be between 0 and 12");
        }
    }
}
