package com.holonplatform.multitenant.billing.webhook;

import java.time.Instant;
import java.util.Objects;

/**
 * Provider-neutral, normalised inbound payment event produced by a
 * {@link PaymentWebhookEventParser}.
 *
 * <p>The framework only acts on events with a known {@link PaymentWebhookEventType} and a known
 * tenant; anything else is refused before any state is changed.
 *
 * @param providerId gateway identifier (must match the request's provider)
 * @param eventId    provider-assigned, globally unique event id — the deduplication key
 * @param type       normalised event type; never null
 * @param tenantId   tenant the event belongs to; never null or blank
 * @param resourceId local resource the event is about (invoice id for invoice events); may be
 *                   null for events without a per-resource identity
 * @param occurredAt when the provider says the event happened — used to reject out-of-order
 *                   deliveries; never null
 */
public record PaymentWebhookEvent(String providerId, String eventId, PaymentWebhookEventType type,
        String tenantId, String resourceId, Instant occurredAt) {

    public PaymentWebhookEvent {
        Objects.requireNonNull(providerId, "providerId must not be null");
        if (providerId.isBlank()) {
            throw new IllegalArgumentException("providerId must not be blank");
        }
        Objects.requireNonNull(eventId, "eventId must not be null");
        if (eventId.isBlank()) {
            throw new IllegalArgumentException("eventId must not be blank");
        }
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        if (tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId must not be blank");
        }
        Objects.requireNonNull(occurredAt, "occurredAt must not be null");
    }
}
