package com.holonplatform.multitenant.billing.payment;

/**
 * Thrown when a payment gateway operation cannot be completed, or when the gateway is asked to
 * do something that would be unsafe (for example reusing an idempotency key for a different
 * charge).
 *
 * <p>Callers must treat this exception as "the outcome is unknown / not confirmed" and must
 * never mark an invoice paid because it was caught.
 */
public class PaymentGatewayException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public PaymentGatewayException(String message) {
        super(message);
    }

    public PaymentGatewayException(String message, Throwable cause) {
        super(message, cause);
    }
}
