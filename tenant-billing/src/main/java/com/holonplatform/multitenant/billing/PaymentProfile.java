package com.holonplatform.multitenant.billing;

import com.holonplatform.multitenant.PlatformSchema;
import com.holonplatform.multitenant.billing.payment.PaymentMethodType;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Objects;

/**
 * JPA entity holding the payment-provider references for a tenant: which provider issued the
 * customer, and which of that customer's payment methods is the default used for invoice
 * charging.
 *
 * <p>Only opaque provider references are stored — never card data. The provider id is stored
 * alongside the references so switching providers is detected instead of charging the old
 * provider with the new provider's reference.
 */
// The entity name is the one Holon's bean datastore derives from the class (the simple name,
// lower-cased). A custom name is not honoured on that path: every BeanDatastoreHelper query on
// this entity then fails at runtime with "Could not resolve root entity", because Hibernate only
// knows the entity under the name declared here. The table keeps its tenant_billing_ prefix, which
// is what keeps it out of a consuming application's way.
@Entity(name = "paymentprofile")
@Table(name = "tenant_billing_payment_profile", schema = PlatformSchema.MARKER)
public class PaymentProfile {

    @Id
    @Column(name = "TENANT_ID", nullable = false, length = 100)
    private String tenantId;

    @Column(name = "PROVIDER_ID", nullable = false, length = 100)
    private String providerId;

    @Column(name = "CUSTOMER_REF", nullable = false, length = 255)
    private String customerRef;

    @Column(name = "PAYMENT_METHOD_REF", length = 255)
    private String paymentMethodRef;

    @Enumerated(EnumType.STRING)
    @Column(name = "METHOD_TYPE", length = 50)
    private PaymentMethodType methodType;

    @Column(name = "LAST4", length = 10)
    private String last4;

    @Column(name = "EXP_MONTH")
    private Integer expMonth;

    @Column(name = "EXP_YEAR")
    private Integer expYear;

    @Column(name = "UPDATED_AT", nullable = false)
    private Instant updatedAt;

    /** JPA-required no-arg constructor (must be public — see {@link Subscription}'s Javadoc). */
    public PaymentProfile() {
    }

    public PaymentProfile(String tenantId, String providerId, String customerRef,
            String paymentMethodRef, PaymentMethodType methodType, String last4, Integer expMonth,
            Integer expYear, Instant updatedAt) {
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
        this.providerId = Objects.requireNonNull(providerId, "providerId must not be null");
        this.customerRef = Objects.requireNonNull(customerRef, "customerRef must not be null");
        this.paymentMethodRef = paymentMethodRef;
        this.methodType = methodType;
        this.last4 = last4;
        this.expMonth = expMonth;
        this.expYear = expYear;
        this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt must not be null");
    }

    // ── Record-style accessors ────────────────────────────────────────────────

    public String tenantId() { return tenantId; }
    public String providerId() { return providerId; }
    public String customerRef() { return customerRef; }
    public String paymentMethodRef() { return paymentMethodRef; }
    public PaymentMethodType methodType() { return methodType; }
    public String last4() { return last4; }
    public Integer expMonth() { return expMonth; }
    public Integer expYear() { return expYear; }
    public Instant updatedAt() { return updatedAt; }

    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = tenantId; }

    public String getProviderId() { return providerId; }
    public void setProviderId(String providerId) { this.providerId = providerId; }

    public String getCustomerRef() { return customerRef; }
    public void setCustomerRef(String customerRef) { this.customerRef = customerRef; }

    public String getPaymentMethodRef() { return paymentMethodRef; }
    public void setPaymentMethodRef(String paymentMethodRef) { this.paymentMethodRef = paymentMethodRef; }

    public PaymentMethodType getMethodType() { return methodType; }
    public void setMethodType(PaymentMethodType methodType) { this.methodType = methodType; }

    public String getLast4() { return last4; }
    public void setLast4(String last4) { this.last4 = last4; }

    public Integer getExpMonth() { return expMonth; }
    public void setExpMonth(Integer expMonth) { this.expMonth = expMonth; }

    public Integer getExpYear() { return expYear; }
    public void setExpYear(Integer expYear) { this.expYear = expYear; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }

    /** Returns a copy carrying the newly attached payment method. */
    public PaymentProfile withPaymentMethod(String newPaymentMethodRef, PaymentMethodType newMethodType,
            String newLast4, Integer newExpMonth, Integer newExpYear, Instant when) {
        return new PaymentProfile(tenantId, providerId, customerRef, newPaymentMethodRef, newMethodType,
                newLast4, newExpMonth, newExpYear, when);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof PaymentProfile other)) return false;
        return Objects.equals(tenantId, other.tenantId)
                && Objects.equals(providerId, other.providerId)
                && Objects.equals(customerRef, other.customerRef)
                && Objects.equals(paymentMethodRef, other.paymentMethodRef)
                && methodType == other.methodType
                && Objects.equals(last4, other.last4)
                && Objects.equals(expMonth, other.expMonth)
                && Objects.equals(expYear, other.expYear)
                && Objects.equals(updatedAt, other.updatedAt);
    }

    @Override
    public int hashCode() {
        return Objects.hash(tenantId, providerId, customerRef, paymentMethodRef, methodType, last4,
                expMonth, expYear, updatedAt);
    }

    @Override
    public String toString() {
        return "PaymentProfile[tenantId=" + tenantId + ", providerId=" + providerId
                + ", customerRef=" + customerRef + ", paymentMethodRef=" + paymentMethodRef + "]";
    }
}
