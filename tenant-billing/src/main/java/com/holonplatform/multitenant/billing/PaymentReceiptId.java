package com.holonplatform.multitenant.billing;

import java.io.Serializable;
import java.util.Objects;

/**
 * Composite primary key of {@link PaymentReceipt}: one row per (tenant, receiptId).
 *
 * <p>The operator tables hold every tenant's rows in one platform schema, and the natural id
 * alone is not unique across tenants: invoice numbers come from a per-tenant sequence, so two
 * tenants both have {@code INV-000001}, and every id derived from one (receipt, plan upgrade,
 * refund) inherits that. The tenant therefore belongs in the key, exactly as the platform DDL
 * declares it.
 */
public class PaymentReceiptId implements Serializable {

    private static final long serialVersionUID = 1L;

    private String receiptId;
    private String tenantId;

    /** Required by JPA. */
    public PaymentReceiptId() {
    }

    public PaymentReceiptId(String receiptId, String tenantId) {
        this.receiptId = receiptId;
        this.tenantId = tenantId;
    }

    public String getReceiptId() {
        return receiptId;
    }

    public void setReceiptId(String receiptId) {
        this.receiptId = receiptId;
    }

    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof PaymentReceiptId that)) {
            return false;
        }
        return Objects.equals(receiptId, that.receiptId) && Objects.equals(tenantId, that.tenantId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(receiptId, tenantId);
    }
}
