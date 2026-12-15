package com.holonplatform.multitenant.billing.webhook;

/**
 * Translates a provider-specific webhook payload into the normalised
 * {@link PaymentWebhookEvent} the framework can apply.
 *
 * <p>Provider payload shapes differ, so the framework does not ship a JSON parser for them: an
 * application supplies one bean per provider. Implementations must:
 * <ul>
 *   <li>parse the <em>same</em> raw body the signature verifier checked (never re-fetch or
 *       re-serialise);</li>
 *   <li>map only events it genuinely understands, throwing {@link UnknownWebhookEventException}
 *       for anything else so unknown events are refused rather than treated as no-ops;</li>
 *   <li>supply the provider's event id, its occurrence timestamp, and the tenant id the event
 *       belongs to. Missing tenant/event id is a malformed payload and must throw.</li>
 * </ul>
 */
@FunctionalInterface
public interface PaymentWebhookEventParser {

    /**
     * Parses a verified webhook request.
     *
     * @param request the request (already signature-verified by the service); must not be null
     * @return the normalised event; must not be null
     * @throws UnknownWebhookEventException if the event type is not supported
     * @throws RuntimeException if the payload is malformed
     */
    PaymentWebhookEvent parse(PaymentWebhookRequest request);
}
