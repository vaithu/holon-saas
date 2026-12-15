package com.holonplatform.multitenant.billing.webhook;

/**
 * Verifies the authenticity of an inbound payment webhook.
 *
 * <h2>Fail closed</h2>
 * <p>Implementations must return {@code false} — never throw an optimistic result — when the
 * secret is not configured, the signature header is missing, the timestamp is outside the
 * tolerance window, or the recomputed signature does not match. Returning {@code true} without
 * proof lets anyone mark invoices paid by posting a forged body.
 *
 * <p>Signature comparison must be constant-time ({@link java.security.MessageDigest#isEqual}).
 */
@FunctionalInterface
public interface WebhookSignatureVerifier {

    /**
     * Returns {@code true} only when the request's signature is cryptographically valid.
     *
     * @param request the raw inbound request; must not be null
     */
    boolean verify(PaymentWebhookRequest request);
}
