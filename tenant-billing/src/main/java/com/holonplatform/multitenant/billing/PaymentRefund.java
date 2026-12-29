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
import jakarta.persistence.UniqueConstraint;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * JPA entity holding one refund of a settled invoice.
 *
 * <h2>Why a refund is a row</h2>
 * <p>A refund is money going back, and the gateway call that moves it leaves nothing behind in the
 * platform: the invoice still reads {@code PAID} and the receipt still says what was paid. Without
 * a record of its own, an operator console could refund a charge and show nothing afterwards - the
 * screen would look exactly as it did before the money moved. This row is what makes a refund
 * visible, countable and bounded: it names the charge it refunds, the amount, the reason and how
 * the gateway answered.
 *
 * <h2>What a refund deliberately does not do</h2>
 * <p>It does not un-pay the invoice, does not rewrite the receipt (a receipt is written once and
 * never changed) and does not move the tenant back to an earlier plan. A refund returns money; a
 * plan change is a separate, explicit decision. Reading the two together is the console's job.
 *
 * <h2>Lifecycle</h2>
 * <p>A row is inserted as {@link PaymentRefundStatus#REQUESTED} <em>before</em> the gateway is
 * called, so a process that stops between the two leaves a record of the intent rather than a
 * silent gap. The gateway's answer then moves it once, with a guarded update, to
 * {@code SUCCEEDED}, {@code FAILED}, {@code PENDING} or {@code UNKNOWN}. An {@code UNKNOWN}
 * answer is never treated as a failure: it stays reserved, because the money may have moved.
 */
// The entity name is the one Holon's bean datastore derives from the class (the simple name,
// lower-cased). A custom name is not honoured on that path: every BeanDatastoreHelper query on
// this entity then fails at runtime with "Could not resolve root entity".
@IdClass(PaymentRefundId.class)
@Entity(name = "paymentrefund")
@Table(name = "tenant_billing_payment_refund", schema = PlatformSchema.MARKER, indexes = {
        @Index(name = "idx_tenant_billing_refund_tenant", columnList = "TENANT_ID"),
        @Index(name = "idx_tenant_billing_refund_invoice", columnList = "INVOICE_ID")
}, uniqueConstraints = {
        // One sequence number per invoice: two concurrent refunds cannot both take the same one,
        // so the loser fails instead of writing a second row with the same id.
        @UniqueConstraint(name = "uq_tenant_billing_refund_sequence", columnNames = { "INVOICE_ID", "SEQUENCE" }),
        // The idempotency key is what makes a retried refund a replay rather than a second refund.
        @UniqueConstraint(name = "uq_tenant_billing_refund_idempotency", columnNames = { "TENANT_ID",
                "IDEMPOTENCY_KEY" })
})
public class PaymentRefund {

    /** Prefix of every refund id. */
    public static final String REFUND_ID_PREFIX = "RFD-";

    @Id
    @Column(name = "REFUND_ID", nullable = false, length = 160)
    private String refundId;

    @Id
    @Column(name = "TENANT_ID", nullable = false, length = 100)
    private String tenantId;

    @Column(name = "INVOICE_ID", nullable = false, length = 100)
    private String invoiceId;

    /** One-based position of this refund among the refunds of its invoice. */
    @Column(name = "SEQUENCE", nullable = false)
    private int sequence;

    /** The provider charge this refund returns money from; copied from the receipt, never typed. */
    @Column(name = "PROVIDER_CHARGE_REF", nullable = false, length = 255)
    private String providerChargeRef;

    /** The provider's reference for the refund itself; null until the gateway creates one. */
    @Column(name = "PROVIDER_REFUND_REF", length = 255)
    private String providerRefundRef;

    @Column(name = "AMOUNT", nullable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(name = "CURRENCY", nullable = false, length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(name = "STATUS", nullable = false, length = 50)
    private PaymentRefundStatus status;

    /** Why the refund was made, in the operator's words; may be null. */
    @Column(name = "REASON", length = 500)
    private String reason;

    /** Short failure code from the gateway; null unless the refund failed or is unknown. */
    @Column(name = "FAILURE_CODE", length = 100)
    private String failureCode;

    /** What the gateway said; null unless the refund failed or is unknown. */
    @Column(name = "MESSAGE", length = 500)
    private String message;

    @Column(name = "IDEMPOTENCY_KEY", nullable = false, length = 120)
    private String idempotencyKey;

    @Column(name = "REQUESTED_AT", nullable = false)
    private Instant requestedAt;

    /** When the gateway answered; null while the request is still open. */
    @Column(name = "PROCESSED_AT")
    private Instant processedAt;

    /** JPA-required no-arg constructor (must be public - see {@link Subscription}'s Javadoc). */
    public PaymentRefund() {
    }

    public PaymentRefund(String refundId, String tenantId, String invoiceId, int sequence,
            String providerChargeRef, String providerRefundRef, BigDecimal amount, String currency,
            PaymentRefundStatus status, String reason, String failureCode, String message,
            String idempotencyKey, Instant requestedAt, Instant processedAt) {
        this.refundId = Objects.requireNonNull(refundId, "refundId must not be null");
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
        this.invoiceId = Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        this.sequence = sequence;
        this.providerChargeRef = Objects.requireNonNull(providerChargeRef,
                "providerChargeRef must not be null");
        this.providerRefundRef = providerRefundRef;
        this.amount = Objects.requireNonNull(amount, "amount must not be null");
        this.currency = Objects.requireNonNull(currency, "currency must not be null");
        this.status = Objects.requireNonNull(status, "status must not be null");
        this.reason = reason;
        this.failureCode = failureCode;
        this.message = message;
        this.idempotencyKey = Objects.requireNonNull(idempotencyKey, "idempotencyKey must not be null");
        this.requestedAt = Objects.requireNonNull(requestedAt, "requestedAt must not be null");
        this.processedAt = processedAt;
    }

    /**
     * The refund id of an invoice's n-th refund: {@code RFD-} followed by the invoice id and the
     * sequence number.
     *
     * @param invoiceId the refunded invoice; must not be null
     * @param sequence  one-based position among that invoice's refunds
     * @return the refund id
     */
    public static String refundIdFor(String invoiceId, int sequence) {
        Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        if (sequence < 1) {
            throw new IllegalArgumentException("sequence must be at least 1");
        }
        return REFUND_ID_PREFIX + invoiceId + "-" + sequence;
    }

    /** A refund that has been asked for and not yet answered by the gateway. */
    public static PaymentRefund requested(String refundId, String tenantId, String invoiceId, int sequence,
            String providerChargeRef, BigDecimal amount, String currency, String idempotencyKey, String reason,
            Instant requestedAt) {
        return new PaymentRefund(refundId, tenantId, invoiceId, sequence, providerChargeRef, null, amount,
                currency, PaymentRefundStatus.REQUESTED, reason, null, null, idempotencyKey, requestedAt, null);
    }

    /**
     * A copy carrying the gateway's answer.
     *
     * <p>Monotonic like the invoice's own settlement: a refund that already carries an answer is
     * returned unchanged, so a replayed answer cannot move its status or its timestamp.
     *
     * @param answer when the gateway answered; must not be null
     * @return the answered copy, or this instance when it is no longer {@code REQUESTED}
     */
    public PaymentRefund withAnswer(PaymentRefundStatus status, String providerRefundRef, String failureCode,
            String message, Instant answer) {
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(answer, "answer must not be null");
        if (this.status != PaymentRefundStatus.REQUESTED) {
            return this;
        }
        return new PaymentRefund(refundId, tenantId, invoiceId, sequence, providerChargeRef, providerRefundRef,
                amount, currency, status, reason, failureCode, message, idempotencyKey, requestedAt, answer);
    }

    // ── Record-style accessors ────────────────────────────────────────────────

    public String refundId() { return refundId; }
    public String tenantId() { return tenantId; }
    public String invoiceId() { return invoiceId; }
    public int sequence() { return sequence; }
    public String providerChargeRef() { return providerChargeRef; }
    public String providerRefundRef() { return providerRefundRef; }
    public BigDecimal amount() { return amount; }
    public String currency() { return currency; }
    public PaymentRefundStatus status() { return status; }
    public String reason() { return reason; }
    public String failureCode() { return failureCode; }
    public String message() { return message; }
    public String idempotencyKey() { return idempotencyKey; }
    public Instant requestedAt() { return requestedAt; }
    public Instant processedAt() { return processedAt; }

    // ── JavaBean accessors ────────────────────────────────────────────────────
    // Required for Holon Datastore persistence: its BeanIntrospector only recognises
    // getXxx/setXxx, so without these the introspected PropertySet is empty.

    public String getRefundId() { return refundId; }
    public void setRefundId(String refundId) { this.refundId = refundId; }

    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = tenantId; }

    public String getInvoiceId() { return invoiceId; }
    public void setInvoiceId(String invoiceId) { this.invoiceId = invoiceId; }

    public int getSequence() { return sequence; }
    public void setSequence(int sequence) { this.sequence = sequence; }

    public String getProviderChargeRef() { return providerChargeRef; }
    public void setProviderChargeRef(String providerChargeRef) { this.providerChargeRef = providerChargeRef; }

    public String getProviderRefundRef() { return providerRefundRef; }
    public void setProviderRefundRef(String providerRefundRef) { this.providerRefundRef = providerRefundRef; }

    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }

    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }

    public PaymentRefundStatus getStatus() { return status; }
    public void setStatus(PaymentRefundStatus status) { this.status = status; }

    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }

    public String getFailureCode() { return failureCode; }
    public void setFailureCode(String failureCode) { this.failureCode = failureCode; }

    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }

    public String getIdempotencyKey() { return idempotencyKey; }
    public void setIdempotencyKey(String idempotencyKey) { this.idempotencyKey = idempotencyKey; }

    public Instant getRequestedAt() { return requestedAt; }
    public void setRequestedAt(Instant requestedAt) { this.requestedAt = requestedAt; }

    public Instant getProcessedAt() { return processedAt; }
    public void setProcessedAt(Instant processedAt) { this.processedAt = processedAt; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof PaymentRefund other)) return false;
        return sequence == other.sequence
                && Objects.equals(refundId, other.refundId)
                && Objects.equals(tenantId, other.tenantId)
                && Objects.equals(invoiceId, other.invoiceId)
                && Objects.equals(providerChargeRef, other.providerChargeRef)
                && Objects.equals(providerRefundRef, other.providerRefundRef)
                && Objects.equals(amount, other.amount)
                && Objects.equals(currency, other.currency)
                && status == other.status
                && Objects.equals(reason, other.reason)
                && Objects.equals(failureCode, other.failureCode)
                && Objects.equals(message, other.message)
                && Objects.equals(idempotencyKey, other.idempotencyKey)
                && Objects.equals(requestedAt, other.requestedAt)
                && Objects.equals(processedAt, other.processedAt);
    }

    @Override
    public int hashCode() {
        return Objects.hash(refundId, tenantId, invoiceId, sequence, providerChargeRef, providerRefundRef, amount,
                currency, status, reason, failureCode, message, idempotencyKey, requestedAt, processedAt);
    }

    @Override
    public String toString() {
        return "PaymentRefund[refundId=" + refundId + ", tenantId=" + tenantId + ", invoiceId=" + invoiceId
                + ", amount=" + amount + " " + currency + ", status=" + status + "]";
    }
}
