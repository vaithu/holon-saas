package com.holonplatform.multitenant.security.idp;

import java.util.List;
import java.util.Optional;

/**
 * SPI for storing per-tenant identity-provider configuration.
 *
 * <p>This is the extension point an application's OIDC/SAML client reads from. Tenant lookups
 * performed through {@link TenantIdentityProviderService} are gated on
 * {@code TenantFeature.SSO}.
 */
public interface TenantIdentityProviderRegistry {

    List<TenantIdentityProvider> list(String tenantId);

    Optional<TenantIdentityProvider> find(String tenantId, String providerId);

    /** Inserts or updates a provider configuration (matched by tenant + provider id). */
    TenantIdentityProvider save(TenantIdentityProvider provider);

    /** Deletes a provider configuration; returns {@code true} if one existed. */
    boolean delete(String tenantId, String providerId);
}
