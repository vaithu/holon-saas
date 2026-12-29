package com.holonplatform.multitenant.billing;

import java.io.Serializable;
import java.util.Objects;

/**
 * Composite primary key of {@link PlanUpgrade}: one row per (tenant, upgradeId).
 *
 * <p>The operator tables hold every tenant's rows in one platform schema, and the natural id
 * alone is not unique across tenants: invoice numbers come from a per-tenant sequence, so two
 * tenants both have {@code INV-000001}, and every id derived from one (receipt, plan upgrade,
 * refund) inherits that. The tenant therefore belongs in the key, exactly as the platform DDL
 * declares it.
 */
public class PlanUpgradeId implements Serializable {

    private static final long serialVersionUID = 1L;

    private String upgradeId;
    private String tenantId;

    /** Required by JPA. */
    public PlanUpgradeId() {
    }

    public PlanUpgradeId(String upgradeId, String tenantId) {
        this.upgradeId = upgradeId;
        this.tenantId = tenantId;
    }

    public String getUpgradeId() {
        return upgradeId;
    }

    public void setUpgradeId(String upgradeId) {
        this.upgradeId = upgradeId;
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
        if (!(other instanceof PlanUpgradeId that)) {
            return false;
        }
        return Objects.equals(upgradeId, that.upgradeId) && Objects.equals(tenantId, that.tenantId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(upgradeId, tenantId);
    }
}
