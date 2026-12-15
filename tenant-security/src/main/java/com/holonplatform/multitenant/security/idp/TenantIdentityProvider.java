package com.holonplatform.multitenant.security.idp;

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
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Per-tenant external identity-provider configuration (extension point for SSO).
 *
 * <h2>No secrets stored here</h2>
 * <p>The model stores a {@code clientSecretReference} (for example the name of a secret in the
 * application's secret store), never the client secret itself. Client secrets must not be
 * persisted in the tenant schema or exposed through an API response.
 *
 * <p>The {@link #type} column is {@code @Enumerated(EnumType.STRING)} and is exposed as a
 * {@code PathProperty<IdentityProviderType>} in the property model.
 */
@Entity(name = "tenantidentityprovider")
@Table(name = "tenant_identity_providers", indexes = {
        @Index(name = "idx_idp_tenant_provider", columnList = "tenant_id, provider_id", unique = true)
})
public class TenantIdentityProvider {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "tenant_id", nullable = false, length = 255)
    private String tenantId;

    @Column(name = "provider_id", nullable = false, length = 100)
    private String providerId;

    @Column(name = "type", nullable = false, length = 32)
    @Enumerated(EnumType.STRING)
    private IdentityProviderType type;

    @Column(name = "display_name", length = 255)
    private String displayName;

    @Column(name = "issuer_url", length = 1000)
    private String issuerUrl;

    @Column(name = "client_id", length = 255)
    private String clientId;

    @Column(name = "client_secret_reference", length = 255)
    private String clientSecretReference;

    @Column(name = "metadata_url", length = 1000)
    private String metadataUrl;

    @Column(name = "scopes", nullable = false, columnDefinition = "TEXT")
    private String scopes = "";

    @Column(name = "enabled", nullable = false)
    private boolean enabled = true;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;

    public TenantIdentityProvider() {
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = tenantId; }

    public String getProviderId() { return providerId; }
    public void setProviderId(String providerId) { this.providerId = providerId; }

    public IdentityProviderType getType() { return type; }
    public void setType(IdentityProviderType type) { this.type = type; }

    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }

    public String getIssuerUrl() { return issuerUrl; }
    public void setIssuerUrl(String issuerUrl) { this.issuerUrl = issuerUrl; }

    public String getClientId() { return clientId; }
    public void setClientId(String clientId) { this.clientId = clientId; }

    public String getClientSecretReference() { return clientSecretReference; }
    public void setClientSecretReference(String clientSecretReference) { this.clientSecretReference = clientSecretReference; }

    public String getMetadataUrl() { return metadataUrl; }
    public void setMetadataUrl(String metadataUrl) { this.metadataUrl = metadataUrl; }

    public String getScopes() { return scopes; }
    public void setScopes(String scopes) { this.scopes = scopes != null ? scopes : ""; }

    /**
     * Convenience mutator for the scope set. Not named {@code setScopes} so bean introspection
     * sees one setter for the {@code scopes} property.
     */
    public void scopes(Set<String> scopeSet) {
        if (scopeSet == null || scopeSet.isEmpty()) {
            this.scopes = "";
            return;
        }
        // Sorted, not insertion-ordered: a Set has no order, and Set.of(...).iterator() order is
        // unspecified and varies between JVM runs. Without sorting, the same configuration could
        // be persisted as two different strings depending on the caller's Set implementation.
        this.scopes = String.join(",", new java.util.TreeSet<>(scopeSet));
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

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }

    public static Builder builder(String tenantId, String providerId, IdentityProviderType type) {
        return new Builder(tenantId, providerId, type);
    }

    public static final class Builder {

        private final String tenantId;
        private final String providerId;
        private final IdentityProviderType type;
        private String displayName;
        private String issuerUrl;
        private String clientId;
        private String clientSecretReference;
        private String metadataUrl;
        private final Set<String> scopes = new LinkedHashSet<>();
        private boolean enabled = true;

        private Builder(String tenantId, String providerId, IdentityProviderType type) {
            this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
            this.providerId = Objects.requireNonNull(providerId, "providerId must not be null");
            this.type = Objects.requireNonNull(type, "type must not be null");
        }

        public Builder displayName(String displayName) {
            this.displayName = displayName;
            return this;
        }

        public Builder issuerUrl(String issuerUrl) {
            this.issuerUrl = issuerUrl;
            return this;
        }

        public Builder clientId(String clientId) {
            this.clientId = clientId;
            return this;
        }

        public Builder clientSecretReference(String clientSecretReference) {
            this.clientSecretReference = clientSecretReference;
            return this;
        }

        public Builder metadataUrl(String metadataUrl) {
            this.metadataUrl = metadataUrl;
            return this;
        }

        public Builder scopes(Set<String> scopes) {
            this.scopes.clear();
            if (scopes != null) {
                this.scopes.addAll(scopes);
            }
            return this;
        }

        public Builder enabled(boolean enabled) {
            this.enabled = enabled;
            return this;
        }

        public TenantIdentityProvider build() {
            TenantIdentityProvider provider = new TenantIdentityProvider();
            provider.setTenantId(tenantId);
            provider.setProviderId(providerId);
            provider.setType(type);
            provider.setDisplayName(displayName);
            provider.setIssuerUrl(issuerUrl);
            provider.setClientId(clientId);
            provider.setClientSecretReference(clientSecretReference);
            provider.setMetadataUrl(metadataUrl);
            provider.scopes(scopes);
            provider.setEnabled(enabled);
            return provider;
        }
    }
}
