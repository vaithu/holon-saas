package com.holonplatform.multitenant.billing.webhook;

/**
 * Thrown by a {@link PaymentWebhookEventParser} when the payload describes an event type it does
 * not recognise. The webhook service turns this into
 * {@link WebhookOutcome#REFUSED_UNKNOWN_EVENT} and changes nothing.
 */
public class UnknownWebhookEventException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public UnknownWebhookEventException(String message) {
        super(message);
    }
}
