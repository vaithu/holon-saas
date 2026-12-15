package com.holonplatform.multitenant.billing.webhook;

/**
 * Provider-neutral event types the billing module knows how to apply.
 *
 * <p>A provider adapter (a {@link PaymentWebhookEventParser}) translates its wire event names to
 * this enum. Anything it cannot map must be refused (throw
 * {@link UnknownWebhookEventException}) rather than silently ignored — an unknown event is not
 * proof that nothing happened.
 */
public enum PaymentWebhookEventType {

    /** The provider confirms an invoice was paid in full. */
    INVOICE_PAID,

    /** A payment attempt for an invoice failed. */
    INVOICE_PAYMENT_FAILED,

    /** The subscription was cancelled at the provider. */
    SUBSCRIPTION_CANCELLED
}
