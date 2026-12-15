package com.holonplatform.multitenant.security.apikey;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * JPA entity for a tenant-scoped API key / service account credential.
 *
 * <p>Only the hash of the secret is stored; the visible {@link #getPrefix() prefix} identifies the
 * key in listings and audit entries. Scopes are stored as a comma-separated list in a single
 * {@code TEXT} column (rather than an {@code @ElementCollection} join table) for the same reason
 * documented on {@code TenantDetails}: Holon's {@code BeanDatastoreHelper} projects the whole bean
 * and a collection join can silently drop rows whose collection is empty.
 *
 * <p>Revocation and expiry are tracked with nullable timestamps instead of an enum status, so
 * there is no enum-typed column to bind incorrectly in queries. {@link #isUsable(Instant)} is a
 * computed helper and is excluded from Holon's writable property model by
 * {@code TenantCoreBeanPropertyFix}.
 */
@Entity(name = "tenantapikey")
@Table(name = "tenant_api_keys", indexes = {
        @Index(name = "idx_api_key_tenant", columnList = "tenant_id"),
        @Index(name = "idx_api_key_prefix", columnList = "tenant_id, prefix", unique = true)
})
public class TenantApiKey {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "tenant_id", nullable = false, length = 255)
    private String tenantId;

    @Column(name = "prefix", nullable = false, length = 64)
    private String prefix;

    @Column(name = "service_account", length = 255)
    private String serviceAccount;

    @Column(name = "name", nullable = false, length = 255)
    private String name;

    @Column(name = "secret_hash", nullable = false, length = 128)
    private String secretHash;

    @Column(name = "scopes", nullable = false, columnDefinition = "TEXT")
    private String scopes = "";

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "created_by", length = 255)
    private String createdBy;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "last_used_at")
    private Instant lastUsedAt;

    public TenantApiKey() {
    }

    public TenantApiKey(String tenantId, String prefix, String serviceAccount, String name,
                        String secretHash, Set<String> scopes, Instant createdAt, String createdBy,
                        Instant expiresAt) {
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
        this.prefix = Objects.requireNonNull(prefix, "prefix must not be null");
        this.serviceAccount = serviceAccount;
        this.name = Objects.requireNonNull(name, "name must not be null");
        this.secretHash = Objects.requireNonNull(secretHash, "secretHash must not be null");
        this.scopes = joinScopes(scopes);
        this.createdAt = createdAt != null ? createdAt : Instant.now();
        this.createdBy = createdBy;
        this.expiresAt = expiresAt;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = tenantId; }

    public String getPrefix() { return prefix; }
    public void setPrefix(String prefix) { this.prefix = prefix; }

    public String getServiceAccount() { return serviceAccount; }
    public void setServiceAccount(String serviceAccount) { this.serviceAccount = serviceAccount; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getSecretHash() { return secretHash; }
    public void setSecretHash(String secretHash) { this.secretHash = secretHash; }

    /**
     * Comma-separated scope string as persisted. Permission names must not contain commas.
     */
    public String getScopes() { return scopes; }
    public void setScopes(String scopes) { this.scopes = scopes != null ? scopes : ""; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }

    public Instant getExpiresAt() { return expiresAt; }
    public void setExpiresAt(Instant expiresAt) { this.expiresAt = expiresAt; }

    public Instant getRevokedAt() { return revokedAt; }
    public void setRevokedAt(Instant revokedAt) { this.revokedAt = revokedAt; }

    public Instant getLastUsedAt() { return lastUsedAt; }
    public void setLastUsedAt(Instant lastUsedAt) { this.lastUsedAt = lastUsedAt; }

    /**
     * Convenience mutator that stores the scope set in the single text column. Deliberately not
     * named {@code setScopes} so JavaBeans introspection has exactly one setter for the
     * {@code scopes} property.
     */
    public void scopes(Set<String> scopeSet) {
        this.scopes = joinScopes(scopeSet);
    }

    private static String joinScopes(Set<String> scopeSet) {
        if (scopeSet == null || scopeSet.isEmpty()) {
            return "";
        }
        return String.join(",", new LinkedHashSet<>(scopeSet));
    }

    /** Parsed, immutable view of {@link #getScopes()}. */
    public Set<String> scopeSet() {
        if (scopes == null || scopes.isBlank()) {
            return Collections.emptySet();
        }
        Set<String> result = new LinkedHashSet<>();
        for (String part : scopes.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                result.add(trimmed);
            }
        }
        return Collections.unmodifiableSet(result);
    }

    public boolean isRevoked() {
        return revokedAt != null;
    }

    public boolean isExpired(Instant now) {
        return expiresAt != null && !expiresAt.isAfter(now);
    }

    /** Fail-closed usability check: usable only when neither revoked nor expired. */
    public boolean isUsable(Instant now) {
        return !isRevoked() && !isExpired(now);
    }

    @Override
    public String toString() {
        return "TenantApiKey{id=" + id + ", tenantId='" + tenantId + "', prefix='" + prefix
                + "', name='" + name + "', revoked=" + (revokedAt != null)
                + ", expiresAt=" + expiresAt + '}';
    }
}
