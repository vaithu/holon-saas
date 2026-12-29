package com.holonplatform.multitenant.billing;

import java.io.Serializable;
import java.util.Objects;

/**
 * Composite primary key of {@link PaymentRefund}: one row per (tenant, refundId).
 *
 * <p>The operator tables hold every tenant's rows in one platform schema, and the natural id
 * alone is not unique across tenants: invoice numbers come from a per-tenant sequence, so two
 * tenants both have {@code INV-000001}, and every id derived from one (receipt, plan upgrade,
 * refund) inherits that. The tenant therefore belongs in the key, exactly as the platform DDL
 * declares it.
 */
public class PaymentRefundId implements Serializable {

    private static final long serialVersionUID = 1L;

    private String refundId;
    private String tenantId;

    /** Required by JPA. */
    public PaymentRefundId() {
    }

    public PaymentRefundId(String refundId, String tenantId) {
        this.refundId = refundId;
        this.tenantId = tenantId;
    }

    public String getRefundId() {
        return refundId;
    }

    public void setRefundId(String refundId) {
        this.refundId = refundId;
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
        if (!(other instanceof PaymentRefundId that)) {
            return false;
        }
        return Objects.equals(refundId, that.refundId) && Objects.equals(tenantId, that.tenantId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(refundId, tenantId);
    }
}
