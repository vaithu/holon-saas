package com.holonplatform.multitenant.billing;

import jakarta.persistence.IdClass;
import com.holonplatform.multitenant.PlatformSchema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * JPA entity representing one metered usage event for a tenant.
 *
 * <p>Usage is recorded independently of invoicing so that aggregation can happen at the end of
 * a billing period (or by a {@code UsageReconciliationJob}). An optional
 * {@code idempotencyKey} makes ingestion safe to retry: the same key within a tenant resolves to
 * the already-recorded row instead of double-counting usage.
 *
 * <p>As with {@link Invoice} and {@link Subscription}, the public no-arg constructor exists for
 * JPA and for Holon's reflective {@code JpaSave}; every persistent field has JavaBean getters and
 * setters for Holon's bean introspection.
 */
// The entity name is the one Holon's bean datastore derives from the class (the simple name,
// lower-cased). A custom name is not honoured on that path: every BeanDatastoreHelper query on
// this entity then fails at runtime with "Could not resolve root entity", because Hibernate only
// knows the entity under the name declared here. The table keeps its tenant_billing_ prefix, which
// is what keeps it out of a consuming application's way.
@IdClass(UsageRecordId.class)
@Entity(name = "usagerecord")
@Table(name = "tenant_billing_usage_record", schema = PlatformSchema.MARKER, indexes = {
        @Index(name = "idx_tenant_billing_usage_tenant", columnList = "TENANT_ID"),
        @Index(name = "idx_tenant_billing_usage_period", columnList = "TENANT_ID, STATUS, OCCURRED_AT"),
        @Index(name = "uq_tenant_billing_usage_idem", columnList = "TENANT_ID, IDEMPOTENCY_KEY", unique = true)
})
public class UsageRecord {

    @Id
    @Column(name = "USAGE_ID", nullable = false, length = 100)
    private String usageId;

    @Id
    @Column(name = "TENANT_ID", nullable = false, length = 100)
    private String tenantId;

    @Column(name = "METRIC", nullable = false, length = 100)
    private String metric;

    @Column(name = "QUANTITY", nullable = false, precision = 24, scale = 6)
    private BigDecimal quantity;

    @Column(name = "OCCURRED_AT", nullable = false)
    private Instant occurredAt;

    @Column(name = "RECORDED_AT", nullable = false)
    private Instant recordedAt;

    @Column(name = "IDEMPOTENCY_KEY", length = 200)
    private String idempotencyKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "STATUS", nullable = false, length = 50)
    private UsageRecordStatus status;

    @Column(name = "INVOICE_ID", length = 100)
    private String invoiceId;

    /** JPA-required no-arg constructor (must be public — see {@link Subscription}'s Javadoc). */
    public UsageRecord() {
    }

    public UsageRecord(String usageId, String tenantId, String metric, BigDecimal quantity,
            Instant occurredAt, Instant recordedAt, String idempotencyKey, UsageRecordStatus status,
            String invoiceId) {
        this.usageId = Objects.requireNonNull(usageId, "usageId must not be null");
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
        this.metric = Objects.requireNonNull(metric, "metric must not be null");
        this.quantity = Objects.requireNonNull(quantity, "quantity must not be null");
        this.occurredAt = Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        this.recordedAt = Objects.requireNonNull(recordedAt, "recordedAt must not be null");
        this.idempotencyKey = idempotencyKey;
        this.status = Objects.requireNonNull(status, "status must not be null");
        this.invoiceId = invoiceId;
    }

    // ── Record-style accessors ────────────────────────────────────────────────

    public String usageId() { return usageId; }
    public String tenantId() { return tenantId; }
    public String metric() { return metric; }
    public BigDecimal quantity() { return quantity; }
    public Instant occurredAt() { return occurredAt; }
    public Instant recordedAt() { return recordedAt; }
    public String idempotencyKey() { return idempotencyKey; }
    public UsageRecordStatus status() { return status; }
    public String invoiceId() { return invoiceId; }

    // ── JavaBean accessors ────────────────────────────────────────────────────

    public String getUsageId() { return usageId; }
    public void setUsageId(String usageId) { this.usageId = usageId; }

    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = tenantId; }

    public String getMetric() { return metric; }
    public void setMetric(String metric) { this.metric = metric; }

    public BigDecimal getQuantity() { return quantity; }
    public void setQuantity(BigDecimal quantity) { this.quantity = quantity; }

    public Instant getOccurredAt() { return occurredAt; }
    public void setOccurredAt(Instant occurredAt) { this.occurredAt = occurredAt; }

    public Instant getRecordedAt() { return recordedAt; }
    public void setRecordedAt(Instant recordedAt) { this.recordedAt = recordedAt; }

    public String getIdempotencyKey() { return idempotencyKey; }
    public void setIdempotencyKey(String idempotencyKey) { this.idempotencyKey = idempotencyKey; }

    public UsageRecordStatus getStatus() { return status; }
    public void setStatus(UsageRecordStatus status) { this.status = status; }

    public String getInvoiceId() { return invoiceId; }
    public void setInvoiceId(String invoiceId) { this.invoiceId = invoiceId; }

    /**
     * Returns a copy of this record in the given status. Used to mark a row invoiced without
     * mutating an instance that other code may still hold.
     */
    public UsageRecord withStatus(UsageRecordStatus newStatus, String newInvoiceId) {
        return new UsageRecord(usageId, tenantId, metric, quantity, occurredAt, recordedAt,
                idempotencyKey, newStatus, newInvoiceId);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof UsageRecord other)) return false;
        return Objects.equals(usageId, other.usageId)
                && Objects.equals(tenantId, other.tenantId)
                && Objects.equals(metric, other.metric)
                && Objects.equals(quantity, other.quantity)
                && Objects.equals(occurredAt, other.occurredAt)
                && Objects.equals(recordedAt, other.recordedAt)
                && Objects.equals(idempotencyKey, other.idempotencyKey)
                && status == other.status
                && Objects.equals(invoiceId, other.invoiceId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(usageId, tenantId, metric, quantity, occurredAt, recordedAt,
                idempotencyKey, status, invoiceId);
    }

    @Override
    public String toString() {
        return "UsageRecord[usageId=" + usageId + ", tenantId=" + tenantId + ", metric=" + metric
                + ", quantity=" + quantity + ", occurredAt=" + occurredAt + ", status=" + status
                + ", invoiceId=" + invoiceId + "]";
    }

    // ── Factory / Builder ─────────────────────────────────────────────────────

    public static Builder builder(String tenantId, String metric, BigDecimal quantity) {
        return new Builder(tenantId, metric, quantity);
    }

    public static final class Builder {

        private String usageId = UUID.randomUUID().toString();
        private final String tenantId;
        private final String metric;
        private final BigDecimal quantity;
        private Instant occurredAt = Instant.now();
        private Instant recordedAt = Instant.now();
        private String idempotencyKey;
        private UsageRecordStatus status = UsageRecordStatus.RECORDED;
        private String invoiceId;

        private Builder(String tenantId, String metric, BigDecimal quantity) {
            this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
            this.metric = Objects.requireNonNull(metric, "metric must not be null");
            this.quantity = Objects.requireNonNull(quantity, "quantity must not be null");
        }

        public Builder usageId(String usageId) { this.usageId = Objects.requireNonNull(usageId); return this; }
        public Builder occurredAt(Instant occurredAt) { this.occurredAt = Objects.requireNonNull(occurredAt); return this; }
        public Builder recordedAt(Instant recordedAt) { this.recordedAt = Objects.requireNonNull(recordedAt); return this; }
        public Builder idempotencyKey(String idempotencyKey) { this.idempotencyKey = idempotencyKey; return this; }
        public Builder status(UsageRecordStatus status) { this.status = Objects.requireNonNull(status); return this; }
        public Builder invoiceId(String invoiceId) { this.invoiceId = invoiceId; return this; }

        public UsageRecord build() {
            return new UsageRecord(usageId, tenantId, metric, quantity, occurredAt, recordedAt,
                    idempotencyKey, status, invoiceId);
        }
    }
}
