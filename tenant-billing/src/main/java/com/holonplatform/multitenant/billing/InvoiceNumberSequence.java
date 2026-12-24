package com.holonplatform.multitenant.billing;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Objects;

/**
 * JPA entity holding one gap-free invoice number counter.
 *
 * <p>The table lives in the tenant schema, so the shipped implementation numbers invoices
 * per tenant. A row is incremented with a compare-and-set update (see
 * {@code InvoiceNumberSequenceDatastoreHelper#compareAndIncrement}) inside the same transaction
 * that inserts the invoice: a rolled back invoice rolls back its number too, which is what makes
 * the sequence gap-free. An application that needs platform-wide numbering supplies its own
 * {@code InvoiceNumberGenerator} bean.
 */
// The entity name is the one Holon's bean datastore derives from the class (the simple name,
// lower-cased). A custom name is not honoured on that path: every BeanDatastoreHelper query on
// this entity then fails at runtime with "Could not resolve root entity", because Hibernate only
// knows the entity under the name declared here. The table keeps its tenant_billing_ prefix, which
// is what keeps it out of a consuming application's way.
@Entity(name = "invoicenumbersequence")
@Table(name = "tenant_billing_invoice_sequence")
public class InvoiceNumberSequence {

    @Id
    @Column(name = "SEQUENCE_KEY", nullable = false, length = 100)
    private String sequenceKey;

    @Column(name = "CURRENT_VALUE", nullable = false)
    private Long currentValue;

    @Column(name = "UPDATED_AT", nullable = false)
    private Instant updatedAt;

    public InvoiceNumberSequence() {
    }

    public InvoiceNumberSequence(String sequenceKey, Long currentValue, Instant updatedAt) {
        this.sequenceKey = Objects.requireNonNull(sequenceKey, "sequenceKey must not be null");
        this.currentValue = Objects.requireNonNull(currentValue, "currentValue must not be null");
        this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt must not be null");
    }

    public String sequenceKey() { return sequenceKey; }
    public Long currentValue() { return currentValue; }
    public Instant updatedAt() { return updatedAt; }

    public String getSequenceKey() { return sequenceKey; }
    public void setSequenceKey(String sequenceKey) { this.sequenceKey = sequenceKey; }

    public Long getCurrentValue() { return currentValue; }
    public void setCurrentValue(Long currentValue) { this.currentValue = currentValue; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof InvoiceNumberSequence other)) return false;
        return Objects.equals(sequenceKey, other.sequenceKey)
                && Objects.equals(currentValue, other.currentValue)
                && Objects.equals(updatedAt, other.updatedAt);
    }

    @Override
    public int hashCode() {
        return Objects.hash(sequenceKey, currentValue, updatedAt);
    }

    @Override
    public String toString() {
        return "InvoiceNumberSequence[sequenceKey=" + sequenceKey + ", currentValue=" + currentValue + "]";
    }
}
