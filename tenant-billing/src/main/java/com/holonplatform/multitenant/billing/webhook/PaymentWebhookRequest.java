package com.holonplatform.multitenant.billing.webhook;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * A raw inbound payment-provider webhook as received by an application endpoint.
 *
 * <p>The raw body is kept as a String and must be passed to signature verification unchanged;
 * re-serialising a parsed JSON body can reorder keys and break a valid HMAC. Headers are matched
 * case-insensitively because HTTP header names are case-insensitive and provider/HTTP client
 * casing varies.
 *
 * @param providerId gateway/provider identifier this request came from
 * @param rawBody    exact request body
 * @param headers    request headers (copied defensively)
 */
public record PaymentWebhookRequest(String providerId, String rawBody, Map<String, String> headers) {

    public PaymentWebhookRequest {
        Objects.requireNonNull(providerId, "providerId must not be null");
        if (providerId.isBlank()) {
            throw new IllegalArgumentException("providerId must not be blank");
        }
        Objects.requireNonNull(rawBody, "rawBody must not be null");
        Objects.requireNonNull(headers, "headers must not be null");
        headers = Collections.unmodifiableMap(new LinkedHashMap<>(headers));
    }

    /** Returns the first header with the given name, ignoring case. */
    public Optional<String> header(String name) {
        if (name == null) {
            return Optional.empty();
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                return Optional.ofNullable(entry.getValue());
            }
        }
        return Optional.empty();
    }
}
