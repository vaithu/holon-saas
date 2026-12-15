package com.holonplatform.multitenant.security.idp;

import com.holonplatform.multitenant.security.idp.internal.TenantIdentityProviderDatastoreHelper;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * {@link TenantIdentityProviderRegistry} backed by Holon Datastore / Hibernate.
 */
public class DatastoreTenantIdentityProviderRegistry implements TenantIdentityProviderRegistry {

    private final TenantIdentityProviderDatastoreHelper helper;

    public DatastoreTenantIdentityProviderRegistry(TenantIdentityProviderDatastoreHelper helper) {
        this.helper = Objects.requireNonNull(helper, "helper must not be null");
    }

    @Override
    public List<TenantIdentityProvider> list(String tenantId) {
        return helper.list(tenantId);
    }

    @Override
    public Optional<TenantIdentityProvider> find(String tenantId, String providerId) {
        return helper.find(tenantId, providerId);
    }

    @Override
    public TenantIdentityProvider save(TenantIdentityProvider provider) {
        return helper.save(provider);
    }

    @Override
    public boolean delete(String tenantId, String providerId) {
        return helper.delete(tenantId, providerId);
    }
}
