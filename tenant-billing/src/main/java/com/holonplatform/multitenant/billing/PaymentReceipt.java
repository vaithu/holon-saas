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
 * JPA entity holding the receipt issued when an invoice is settled.
 *
 * <p>A receipt is a stored record, not a view: it is written once, when the payment is verified,
 * and never rewritten. What it freezes is what an operator or a tenant has to be able to show
 * later - which invoice was paid, how much, in which currency, when, and which provider charge
 * settled it - independently of whether the invoice row, the subscription or the tenant record
 * still look the same.
 *
 * <h2>One receipt per invoice</h2>
 * <p>The id is derived from the invoice id ({@link #receiptIdFor(String)}), so issuing is
 * idempotent by construction: a replayed payment confirmation, a dunning retry and a webhook that
 * all reach the same settled invoice produce the same receipt id and the first one wins. There is
 * no status column because a receipt has no lifecycle - an invoice that was paid cannot be unpaid,
 * and the invoice row stays the authority on whether it is settled.
 *
 * <h2>What it deliberately does not hold</h2>
 * <p>No card data and no payment-method reference: the provider charge reference is opaque, and the
 * method the tenant has attached today may not be the one that was charged. The lines of the
 * invoice are not copied either - they are append-only already, so the receipt is read together
 * with them rather than duplicating them.
 */
// The entity name is the one Holon's bean datastore derives from the class (the simple name,
// lower-cased). A custom name is not honoured on that path: every BeanDatastoreHelper query on
// this entity then fails at runtime with "Could not resolve root entity".
@IdClass(PaymentReceiptId.class)
@Entity(name = "paymentreceipt")
@Table(name = "tenant_billing_payment_receipt", schema = PlatformSchema.MARKER, indexes = {
        @Index(name = "idx_tenant_billing_receipt_tenant", columnList = "TENANT_ID"),
        @Index(name = "idx_tenant_billing_receipt_invoice", columnList = "INVOICE_ID")
})
public class PaymentReceipt {

    /** Prefix of every receipt id. */
    public static final String RECEIPT_ID_PREFIX = "RCP-";

    @Id
    @Column(name = "RECEIPT_ID", nullable = false, length = 120)
    private String receiptId;

    @Id
    @Column(name = "TENANT_ID", nullable = false, length = 100)
    private String tenantId;

    @Column(name = "INVOICE_ID", nullable = false, length = 100)
    private String invoiceId;

    /** What was paid, as the invoice stated it. Never recomputed. */
    @Column(name = "AMOUNT", nullable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(name = "CURRENCY", nullable = false, length = 3)
    private String currency;

    /** When the payment was recorded; the invoice's own {@code paidAt}. */
    @Column(name = "PAID_AT", nullable = false)
    private Instant paidAt;

    /** When the receipt was written, which is not necessarily when the payment happened. */
    @Column(name = "ISSUED_AT", nullable = false)
    private Instant issuedAt;

    /** The gateway that settled the invoice; null when no gateway was involved (a zero-amount invoice). */
    @Column(name = "PROVIDER_ID", length = 100)
    private String providerId;

    /** The provider's charge reference; null when no charge was made. */
    @Column(name = "PROVIDER_CHARGE_REF", length = 255)
    private String providerChargeRef;

    /** What was paid for, in one sentence. */
    @Column(name = "DESCRIPTION", nullable = false, length = 500)
    private String description;

    /** JPA-required no-arg constructor (must be public - see {@link Subscription}'s Javadoc). */
    public PaymentReceipt() {
    }

    public PaymentReceipt(String receiptId, String tenantId, String invoiceId, BigDecimal amount,
            String currency, Instant paidAt, Instant issuedAt, String providerId, String providerChargeRef,
            String description) {
        this.receiptId = Objects.requireNonNull(receiptId, "receiptId must not be null");
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
        this.invoiceId = Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        this.amount = Objects.requireNonNull(amount, "amount must not be null");
        this.currency = Objects.requireNonNull(currency, "currency must not be null");
        this.paidAt = Objects.requireNonNull(paidAt, "paidAt must not be null");
        this.issuedAt = Objects.requireNonNull(issuedAt, "issuedAt must not be null");
        this.providerId = providerId;
        this.providerChargeRef = providerChargeRef;
        this.description = Objects.requireNonNull(description, "description must not be null");
    }

    /**
     * The receipt id of an invoice: {@code RCP-} followed by the invoice id.
     *
     * <p>Deriving it is what makes issuing idempotent without a separate uniqueness rule: two
     * confirmations of the same payment compute the same id and the second insert is refused by
     * the primary key.
     *
     * @param invoiceId the settled invoice; must not be null
     * @return the receipt id
     */
    public static String receiptIdFor(String invoiceId) {
        Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        return RECEIPT_ID_PREFIX + invoiceId;
    }

    // ── Record-style accessors ────────────────────────────────────────────────

    public String receiptId() { return receiptId; }
    public String tenantId() { return tenantId; }
    public String invoiceId() { return invoiceId; }
    public BigDecimal amount() { return amount; }
    public String currency() { return currency; }
    public Instant paidAt() { return paidAt; }
    public Instant issuedAt() { return issuedAt; }
    public String providerId() { return providerId; }
    public String providerChargeRef() { return providerChargeRef; }
    public String description() { return description; }

    // ── JavaBean accessors ────────────────────────────────────────────────────
    // Required for Holon Datastore persistence: its BeanIntrospector only recognises
    // getXxx/setXxx, so without these the introspected PropertySet is empty.

    public String getReceiptId() { return receiptId; }
    public void setReceiptId(String receiptId) { this.receiptId = receiptId; }

    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = tenantId; }

    public String getInvoiceId() { return invoiceId; }
    public void setInvoiceId(String invoiceId) { this.invoiceId = invoiceId; }

    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }

    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }

    public Instant getPaidAt() { return paidAt; }
    public void setPaidAt(Instant paidAt) { this.paidAt = paidAt; }

    public Instant getIssuedAt() { return issuedAt; }
    public void setIssuedAt(Instant issuedAt) { this.issuedAt = issuedAt; }

    public String getProviderId() { return providerId; }
    public void setProviderId(String providerId) { this.providerId = providerId; }

    public String getProviderChargeRef() { return providerChargeRef; }
    public void setProviderChargeRef(String providerChargeRef) { this.providerChargeRef = providerChargeRef; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof PaymentReceipt other)) return false;
        return Objects.equals(receiptId, other.receiptId)
                && Objects.equals(tenantId, other.tenantId)
                && Objects.equals(invoiceId, other.invoiceId)
                && Objects.equals(amount, other.amount)
                && Objects.equals(currency, other.currency)
                && Objects.equals(paidAt, other.paidAt)
                && Objects.equals(issuedAt, other.issuedAt)
                && Objects.equals(providerId, other.providerId)
                && Objects.equals(providerChargeRef, other.providerChargeRef)
                && Objects.equals(description, other.description);
    }

    @Override
    public int hashCode() {
        return Objects.hash(receiptId, tenantId, invoiceId, amount, currency, paidAt, issuedAt, providerId,
                providerChargeRef, description);
    }

    @Override
    public String toString() {
        return "PaymentReceipt[receiptId=" + receiptId + ", tenantId=" + tenantId + ", invoiceId=" + invoiceId
                + ", amount=" + amount + ", currency=" + currency + ", paidAt=" + paidAt + "]";
    }
}
