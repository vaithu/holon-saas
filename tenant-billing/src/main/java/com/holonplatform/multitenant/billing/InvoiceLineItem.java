package com.holonplatform.multitenant.billing;

import jakarta.persistence.IdClass;
import com.holonplatform.multitenant.PlatformSchema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * JPA entity representing one line item of an {@link Invoice}.
 *
 * <p>{@link Invoice} stores only a single total, which is enough to collect payment but not
 * enough to explain or audit a usage-based charge. Line items are append-only and carry both the
 * net {@code amount} and the {@code taxAmount} applied to that line, so the invoice total can
 * always be recomputed as {@code sum(amount) + sum(taxAmount)} — a reconciliation job uses that
 * invariant. Persisted separately (rather than as an {@code @ElementCollection}) for the reason
 * documented in {@code V1.1__tenant_framework_module_tables.sql}: Holon's Datastore projects
 * every bean property in one query and an empty collection join table silently drops the parent
 * row.
 */
// The entity name is the one Holon's bean datastore derives from the class (the simple name,
// lower-cased). A custom name is not honoured on that path: every BeanDatastoreHelper query on
// this entity then fails at runtime with "Could not resolve root entity", because Hibernate only
// knows the entity under the name declared here. The table keeps its tenant_billing_ prefix, which
// is what keeps it out of a consuming application's way.
@IdClass(InvoiceLineItemId.class)
@Entity(name = "invoicelineitem")
@Table(name = "tenant_billing_invoice_line_item", schema = PlatformSchema.MARKER, indexes = {
        @Index(name = "idx_tenant_billing_line_item_invoice", columnList = "INVOICE_ID"),
        @Index(name = "idx_tenant_billing_line_item_tenant", columnList = "TENANT_ID")
})
public class InvoiceLineItem {

    @Id
    @Column(name = "LINE_ITEM_ID", nullable = false, length = 100)
    private String lineItemId;

    @Column(name = "INVOICE_ID", nullable = false, length = 100)
    private String invoiceId;

    @Id
    @Column(name = "TENANT_ID", nullable = false, length = 100)
    private String tenantId;

    /** One-based display order within the invoice. */
    @Column(name = "LINE_NUMBER", nullable = false)
    private Integer lineNumber;

    @Column(name = "DESCRIPTION", nullable = false, length = 500)
    private String description;

    /** Usage metric key for usage-based lines; null for non-metered lines. */
    @Column(name = "METRIC", length = 100)
    private String metric;

    @Column(name = "QUANTITY", precision = 24, scale = 6)
    private BigDecimal quantity;

    @Column(name = "UNIT_PRICE", precision = 18, scale = 6)
    private BigDecimal unitPrice;

    /** Net line amount before tax, rounded with the service's explicit rounding mode. */
    @Column(name = "AMOUNT", nullable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(name = "TAX_AMOUNT", nullable = false, precision = 12, scale = 2)
    private BigDecimal taxAmount;

    @Column(name = "CURRENCY", nullable = false, length = 3)
    private String currency;

    @Column(name = "CREATED_AT", nullable = false)
    private Instant createdAt;

    /** JPA-required no-arg constructor (must be public — see {@link Subscription}'s Javadoc). */
    public InvoiceLineItem() {
    }

    public InvoiceLineItem(String lineItemId, String invoiceId, String tenantId, Integer lineNumber,
            String description, String metric, BigDecimal quantity, BigDecimal unitPrice,
            BigDecimal amount, BigDecimal taxAmount, String currency, Instant createdAt) {
        this.lineItemId = Objects.requireNonNull(lineItemId, "lineItemId must not be null");
        this.invoiceId = Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
        this.lineNumber = Objects.requireNonNull(lineNumber, "lineNumber must not be null");
        this.description = Objects.requireNonNull(description, "description must not be null");
        this.metric = metric;
        this.quantity = quantity;
        this.unitPrice = unitPrice;
        this.amount = Objects.requireNonNull(amount, "amount must not be null");
        this.taxAmount = Objects.requireNonNull(taxAmount, "taxAmount must not be null");
        this.currency = Objects.requireNonNull(currency, "currency must not be null");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
    }

    // ── Record-style accessors ────────────────────────────────────────────────

    public String lineItemId() { return lineItemId; }
    public String invoiceId() { return invoiceId; }
    public String tenantId() { return tenantId; }
    public Integer lineNumber() { return lineNumber; }
    public String description() { return description; }
    public String metric() { return metric; }
    public BigDecimal quantity() { return quantity; }
    public BigDecimal unitPrice() { return unitPrice; }
    public BigDecimal amount() { return amount; }
    public BigDecimal taxAmount() { return taxAmount; }
    public String currency() { return currency; }
    public Instant createdAt() { return createdAt; }

    // ── JavaBean accessors ────────────────────────────────────────────────────

    public String getLineItemId() { return lineItemId; }
    public void setLineItemId(String lineItemId) { this.lineItemId = lineItemId; }

    public String getInvoiceId() { return invoiceId; }
    public void setInvoiceId(String invoiceId) { this.invoiceId = invoiceId; }

    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = tenantId; }

    public Integer getLineNumber() { return lineNumber; }
    public void setLineNumber(Integer lineNumber) { this.lineNumber = lineNumber; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public String getMetric() { return metric; }
    public void setMetric(String metric) { this.metric = metric; }

    public BigDecimal getQuantity() { return quantity; }
    public void setQuantity(BigDecimal quantity) { this.quantity = quantity; }

    public BigDecimal getUnitPrice() { return unitPrice; }
    public void setUnitPrice(BigDecimal unitPrice) { this.unitPrice = unitPrice; }

    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }

    public BigDecimal getTaxAmount() { return taxAmount; }
    public void setTaxAmount(BigDecimal taxAmount) { this.taxAmount = taxAmount; }

    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof InvoiceLineItem other)) return false;
        return Objects.equals(lineItemId, other.lineItemId)
                && Objects.equals(invoiceId, other.invoiceId)
                && Objects.equals(tenantId, other.tenantId)
                && Objects.equals(lineNumber, other.lineNumber)
                && Objects.equals(description, other.description)
                && Objects.equals(metric, other.metric)
                && Objects.equals(quantity, other.quantity)
                && Objects.equals(unitPrice, other.unitPrice)
                && Objects.equals(amount, other.amount)
                && Objects.equals(taxAmount, other.taxAmount)
                && Objects.equals(currency, other.currency)
                && Objects.equals(createdAt, other.createdAt);
    }

    @Override
    public int hashCode() {
        return Objects.hash(lineItemId, invoiceId, tenantId, lineNumber, description, metric,
                quantity, unitPrice, amount, taxAmount, currency, createdAt);
    }

    @Override
    public String toString() {
        return "InvoiceLineItem[lineItemId=" + lineItemId + ", invoiceId=" + invoiceId
                + ", lineNumber=" + lineNumber + ", description=" + description + ", amount=" + amount
                + ", taxAmount=" + taxAmount + ", currency=" + currency + "]";
    }
}
