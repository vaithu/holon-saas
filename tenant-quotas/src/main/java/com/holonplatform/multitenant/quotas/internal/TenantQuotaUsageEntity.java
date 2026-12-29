package com.holonplatform.multitenant.quotas.internal;

import com.holonplatform.multitenant.PlatformSchema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * JPA mapping of the {@code tenant_quota_usage} counter row, an operator table created by
 * {@code V2__platform_operator_tables.sql} in the platform schema and keyed by
 * (tenant, quota key).
 *
 * <p>The entity exists so the shared admission ledger is read and updated through the
 * application's JPA persistence unit. The admission decision itself is a single conditional bulk
 * update declared in {@link TenantQuotaUsageRepository} — entity state management is never used on
 * that path, otherwise two instances could read-modify-write the same row.
 *
 * @since 1.1.0
 */
@Entity(name = "tenantquotausage")
@Table(name = "tenant_quota_usage", schema = PlatformSchema.MARKER)
@IdClass(TenantQuotaUsageId.class)
public class TenantQuotaUsageEntity {

    /** Table created in the platform schema by {@code V2__platform_operator_tables.sql}. */
    public static final String TABLE_NAME = "tenant_quota_usage";

    @Id
    @Column(name = "tenant_id", nullable = false, length = 100)
    private String tenantId;

    @Id
    @Column(name = "quota_key", nullable = false, length = 100)
    private String quotaKey;

    @Column(name = "used_units", nullable = false)
    private long usedUnits;

    @Column(name = "updated_at")
    private Instant updatedAt;

    /** JPA / Holon Datastore required no-arg constructor (must be public). */
    public TenantQuotaUsageEntity() {
    }

    public TenantQuotaUsageEntity(String tenantId, String quotaKey, long usedUnits, Instant updatedAt) {
        this.tenantId = tenantId;
        this.quotaKey = quotaKey;
        this.usedUnits = usedUnits;
        this.updatedAt = updatedAt;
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

    public long getUsedUnits() {
        return usedUnits;
    }

    public void setUsedUnits(long usedUnits) {
        this.usedUnits = usedUnits;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
