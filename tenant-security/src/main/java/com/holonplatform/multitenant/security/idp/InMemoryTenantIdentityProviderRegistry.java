package com.holonplatform.multitenant.security.idp;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Non-persistent {@link TenantIdentityProviderRegistry} used when no {@code Datastore} bean is
 * configured and in unit tests.
 */
public class InMemoryTenantIdentityProviderRegistry implements TenantIdentityProviderRegistry {

    private final Map<String, TenantIdentityProvider> providers = new ConcurrentHashMap<>();

    @Override
    public List<TenantIdentityProvider> list(String tenantId) {
        List<TenantIdentityProvider> result = new ArrayList<>();
        for (TenantIdentityProvider provider : providers.values()) {
            if (provider.getTenantId().equals(tenantId)) {
                result.add(provider);
            }
        }
        return result;
    }

    @Override
    public Optional<TenantIdentityProvider> find(String tenantId, String providerId) {
        return Optional.ofNullable(providers.get(key(tenantId, providerId)));
    }

    @Override
    public TenantIdentityProvider save(TenantIdentityProvider provider) {
        providers.put(key(provider.getTenantId(), provider.getProviderId()), provider);
        return provider;
    }

    @Override
    public boolean delete(String tenantId, String providerId) {
        return providers.remove(key(tenantId, providerId)) != null;
    }

    private static String key(String tenantId, String providerId) {
        return tenantId + "|" + providerId;
    }
}
