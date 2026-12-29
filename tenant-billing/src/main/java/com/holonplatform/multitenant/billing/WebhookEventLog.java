package com.holonplatform.multitenant.billing;

import jakarta.persistence.IdClass;
import com.holonplatform.multitenant.PlatformSchema;
import com.holonplatform.multitenant.billing.webhook.PaymentWebhookEventType;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Objects;

/**
 * JPA entity persisting receipt of one inbound payment webhook event.
 *
 * <p>The primary key is {@code providerId + ":" + eventId}, and there is also a unique index on
 * {@code (PROVIDER_ID, EVENT_ID)}. Inserting this row <em>before</em> applying side effects is
 * the deduplication barrier: a replayed delivery hits the unique constraint and is answered as a
 * duplicate without touching the invoice or subscription. The row also stores
 * {@code occurredAt} so an out-of-order delivery can be recognised and recorded as
 * {@link WebhookEventStatus#IGNORED_STALE} instead of reverting newer state.
 */
// The entity name is the one Holon's bean datastore derives from the class (the simple name,
// lower-cased). A custom name is not honoured on that path: every BeanDatastoreHelper query on
// this entity then fails at runtime with "Could not resolve root entity", because Hibernate only
// knows the entity under the name declared here. The table keeps its tenant_billing_ prefix, which
// is what keeps it out of a consuming application's way.
@IdClass(WebhookEventLogId.class)
@Entity(name = "webhookeventlog")
@Table(name = "tenant_billing_webhook_event", schema = PlatformSchema.MARKER, indexes = {
        @Index(name = "uq_tenant_billing_webhook_event", columnList = "PROVIDER_ID, EVENT_ID", unique = true),
        @Index(name = "idx_tenant_billing_webhook_tenant", columnList = "TENANT_ID, RESOURCE_ID, OCCURRED_AT")
})
public class WebhookEventLog {

    @Id
    @Column(name = "EVENT_LOG_ID", nullable = false, length = 320)
    private String eventLogId;

    @Column(name = "PROVIDER_ID", nullable = false, length = 100)
    private String providerId;

    @Column(name = "EVENT_ID", nullable = false, length = 200)
    private String eventId;

    @Enumerated(EnumType.STRING)
    @Column(name = "EVENT_TYPE", nullable = false, length = 50)
    private PaymentWebhookEventType eventType;

    @Id
    @Column(name = "TENANT_ID", nullable = false, length = 100)
    private String tenantId;

    @Column(name = "RESOURCE_ID", length = 100)
    private String resourceId;

    @Column(name = "OCCURRED_AT", nullable = false)
    private Instant occurredAt;

    @Column(name = "RECEIVED_AT", nullable = false)
    private Instant receivedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "STATUS", nullable = false, length = 50)
    private WebhookEventStatus status;

    @Column(name = "PROCESSED_AT")
    private Instant processedAt;

    /** JPA-required no-arg constructor (must be public — see {@link Subscription}'s Javadoc). */
    public WebhookEventLog() {
    }

    public WebhookEventLog(String eventLogId, String providerId, String eventId,
            PaymentWebhookEventType eventType, String tenantId, String resourceId, Instant occurredAt,
            Instant receivedAt, WebhookEventStatus status, Instant processedAt) {
        this.eventLogId = Objects.requireNonNull(eventLogId, "eventLogId must not be null");
        this.providerId = Objects.requireNonNull(providerId, "providerId must not be null");
        this.eventId = Objects.requireNonNull(eventId, "eventId must not be null");
        this.eventType = Objects.requireNonNull(eventType, "eventType must not be null");
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
        this.resourceId = resourceId;
        this.occurredAt = Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        this.receivedAt = Objects.requireNonNull(receivedAt, "receivedAt must not be null");
        this.status = Objects.requireNonNull(status, "status must not be null");
        this.processedAt = processedAt;
    }

    // ── Record-style accessors ────────────────────────────────────────────────

    public String eventLogId() { return eventLogId; }
    public String providerId() { return providerId; }
    public String eventId() { return eventId; }
    public PaymentWebhookEventType eventType() { return eventType; }
    public String tenantId() { return tenantId; }
    public String resourceId() { return resourceId; }
    public Instant occurredAt() { return occurredAt; }
    public Instant receivedAt() { return receivedAt; }
    public WebhookEventStatus status() { return status; }
    public Instant processedAt() { return processedAt; }

    public String getEventLogId() { return eventLogId; }
    public void setEventLogId(String eventLogId) { this.eventLogId = eventLogId; }

    public String getProviderId() { return providerId; }
    public void setProviderId(String providerId) { this.providerId = providerId; }

    public String getEventId() { return eventId; }
    public void setEventId(String eventId) { this.eventId = eventId; }

    public PaymentWebhookEventType getEventType() { return eventType; }
    public void setEventType(PaymentWebhookEventType eventType) { this.eventType = eventType; }

    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = tenantId; }

    public String getResourceId() { return resourceId; }
    public void setResourceId(String resourceId) { this.resourceId = resourceId; }

    public Instant getOccurredAt() { return occurredAt; }
    public void setOccurredAt(Instant occurredAt) { this.occurredAt = occurredAt; }

    public Instant getReceivedAt() { return receivedAt; }
    public void setReceivedAt(Instant receivedAt) { this.receivedAt = receivedAt; }

    public WebhookEventStatus getStatus() { return status; }
    public void setStatus(WebhookEventStatus status) { this.status = status; }

    public Instant getProcessedAt() { return processedAt; }
    public void setProcessedAt(Instant processedAt) { this.processedAt = processedAt; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof WebhookEventLog other)) return false;
        return Objects.equals(eventLogId, other.eventLogId)
                && Objects.equals(providerId, other.providerId)
                && Objects.equals(eventId, other.eventId)
                && eventType == other.eventType
                && Objects.equals(tenantId, other.tenantId)
                && Objects.equals(resourceId, other.resourceId)
                && Objects.equals(occurredAt, other.occurredAt)
                && Objects.equals(receivedAt, other.receivedAt)
                && status == other.status
                && Objects.equals(processedAt, other.processedAt);
    }

    @Override
    public int hashCode() {
        return Objects.hash(eventLogId, providerId, eventId, eventType, tenantId, resourceId,
                occurredAt, receivedAt, status, processedAt);
    }

    @Override
    public String toString() {
        return "WebhookEventLog[eventLogId=" + eventLogId + ", eventType=" + eventType
                + ", tenantId=" + tenantId + ", status=" + status + ", occurredAt=" + occurredAt + "]";
    }
}
