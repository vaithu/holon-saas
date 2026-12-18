package com.holonplatform.multitenant.quotas.internal;

import java.io.Serializable;
import java.util.Objects;

/**
 * Composite primary key of {@code tenant_quota_usage}: one counter row per (tenant, quota key).
 *
 * @since 1.1.0
 */
public class TenantQuotaUsageId implements Serializable {

    private static final long serialVersionUID = 1L;

    private String tenantId;
    private String quotaKey;

    /** Required by JPA. */
    public TenantQuotaUsageId() {
    }

    public TenantQuotaUsageId(String tenantId, String quotaKey) {
        this.tenantId = tenantId;
        this.quotaKey = quotaKey;
    }

    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    public String getQuotaKey() {
        return quotaKey;
    }

    public void setQuotaKey(String quotaKey) {
        this.quotaKey = quotaKey;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof TenantQuotaUsageId that)) {
            return false;
        }
        return Objects.equals(tenantId, that.tenantId) && Objects.equals(quotaKey, that.quotaKey);
    }

    @Override
    public int hashCode() {
        return Objects.hash(tenantId, quotaKey);
    }
}
