package com.holonplatform.multitenant.security.mfa.internal;

import com.holonplatform.multitenant.security.mfa.MfaRequirement;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * JPA entity for a tenant's MFA requirement policy.
 *
 * <p>{@link #requirement} is an {@code @Enumerated(EnumType.STRING)} field and is therefore
 * exposed as a {@code PathProperty<MfaRequirement>} in the property model — never bind it as a
 * String.
 */
@Entity(name = "tenantmfasettingsentity")
@Table(name = "tenant_mfa_settings", indexes = {
        @Index(name = "idx_mfa_setting_tenant", columnList = "tenant_id", unique = true)
})
public class TenantMfaSettingEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "tenant_id", nullable = false, length = 255)
    private String tenantId;

    @Column(name = "requirement", nullable = false, length = 32)
    @Enumerated(EnumType.STRING)
    private MfaRequirement requirement = MfaRequirement.DISABLED;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "updated_by", length = 255)
    private String updatedBy;

    public TenantMfaSettingEntity() {
    }

    public TenantMfaSettingEntity(String tenantId, MfaRequirement requirement, Instant updatedAt,
                                  String updatedBy) {
        this.tenantId = tenantId;
        this.requirement = requirement;
        this.updatedAt = updatedAt;
        this.updatedBy = updatedBy;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = tenantId; }

    public MfaRequirement getRequirement() { return requirement; }
    public void setRequirement(MfaRequirement requirement) { this.requirement = requirement; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }

    public String getUpdatedBy() { return updatedBy; }
    public void setUpdatedBy(String updatedBy) { this.updatedBy = updatedBy; }
}
