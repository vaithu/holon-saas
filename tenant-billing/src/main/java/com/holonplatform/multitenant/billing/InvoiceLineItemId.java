package com.holonplatform.multitenant.billing;

import java.io.Serializable;
import java.util.Objects;

/**
 * Composite primary key of {@link InvoiceLineItem}: one row per (tenant, lineItemId).
 *
 * <p>The operator tables hold every tenant's rows in one platform schema, and the natural id
 * alone is not unique across tenants: invoice numbers come from a per-tenant sequence, so two
 * tenants both have {@code INV-000001}, and every id derived from one (receipt, plan upgrade,
 * refund) inherits that. The tenant therefore belongs in the key, exactly as the platform DDL
 * declares it.
 */
public class InvoiceLineItemId implements Serializable {

    private static final long serialVersionUID = 1L;

    private String lineItemId;
    private String tenantId;

    /** Required by JPA. */
    public InvoiceLineItemId() {
    }

    public InvoiceLineItemId(String lineItemId, String tenantId) {
        this.lineItemId = lineItemId;
        this.tenantId = tenantId;
    }

    public String getLineItemId() {
        return lineItemId;
    }

    public void setLineItemId(String lineItemId) {
        this.lineItemId = lineItemId;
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
        if (!(other instanceof InvoiceLineItemId that)) {
            return false;
        }
        return Objects.equals(lineItemId, that.lineItemId) && Objects.equals(tenantId, that.tenantId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(lineItemId, tenantId);
    }
}
