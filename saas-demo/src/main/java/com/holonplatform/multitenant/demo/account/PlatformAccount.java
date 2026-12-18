package com.holonplatform.multitenant.demo.account;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * JPA mapping of a row in the platform-schema {@code demo_account} table (see
 * {@code db/migration/V1__platform_schema.sql}).
 *
 * <p>Platform-schema data: rows are read and written through {@link PlatformAccountStore}, which
 * wraps every repository call in {@code TenantContext.callInPlatformScope} so the connection is
 * routed to the platform pool even when a tenant is bound to the calling thread (invitation
 * acceptance saves credentials while the invitee's tenant is bound).
 */
@Entity(name = "platformaccount")
@Table(name = "demo_account")
@IdClass(PlatformAccountId.class)
public class PlatformAccount {

    @Id
    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @Id
    @Column(name = "email", nullable = false, length = 255)
    private String email;

    @Column(name = "password_hash", nullable = false, length = 255)
    private String passwordHash;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    /** JPA / Holon Datastore required no-arg constructor (must be public). */
    public PlatformAccount() {
    }

    public PlatformAccount(String tenantId, String email, String passwordHash, Instant createdAt) {
        this.tenantId = tenantId;
        this.email = email;
        this.passwordHash = passwordHash;
        this.createdAt = createdAt;
    }

    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public void setPasswordHash(String passwordHash) {
        this.passwordHash = passwordHash;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
