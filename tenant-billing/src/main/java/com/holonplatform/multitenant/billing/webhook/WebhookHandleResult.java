package com.holonplatform.multitenant.billing.webhook;

import java.util.Objects;

/**
 * Result of {@link PaymentWebhookService#handle(PaymentWebhookRequest)}.
 *
 * @param outcome   outcome; never null
 * @param eventId   provider event id when one was parsed, otherwise null
 * @param message   human-readable detail, never null
 */
public record WebhookHandleResult(WebhookOutcome outcome, String eventId, String message) {

    public WebhookHandleResult {
        Objects.requireNonNull(outcome, "outcome must not be null");
        Objects.requireNonNull(message, "message must not be null");
    }
}
