package com.holonplatform.multitenant.security.idp.internal;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.core.datastore.beans.BeanDatastoreHelper;
import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.multitenant.config.TenantCoreBeanPropertyFix;
import com.holonplatform.multitenant.security.idp.TenantIdentityProvider;
import com.holonplatform.multitenant.security.idp.TenantIdentityProviderProperties;

import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Holon Datastore helper for {@link TenantIdentityProvider}.
 */
public class TenantIdentityProviderDatastoreHelper {

    private final BeanDatastoreHelper<TenantIdentityProvider> helper;

    public TenantIdentityProviderDatastoreHelper(Datastore datastore) {
        TenantCoreBeanPropertyFix.ensureRegistered();
        this.helper = BeanDatastoreHelper.of(datastore, TenantIdentityProvider.class);
    }

    public Optional<TenantIdentityProvider> find(String tenantId, String providerId) {
        try (Stream<TenantIdentityProvider> results = helper.findTop(1,
                QueryFilter.eq(TenantIdentityProviderProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(TenantIdentityProviderProperties.PROVIDER_ID, providerId)))) {
            return results.findFirst();
        }
    }

    public List<TenantIdentityProvider> list(String tenantId) {
        try (Stream<TenantIdentityProvider> results = helper.findAll(
                QueryFilter.eq(TenantIdentityProviderProperties.TENANT_ID, tenantId))) {
            return results.toList();
        }
    }

    public TenantIdentityProvider save(TenantIdentityProvider provider) {
        Optional<TenantIdentityProvider> existing = find(provider.getTenantId(), provider.getProviderId());
        if (existing.isPresent() && existing.get().getId() != null) {
            provider.setId(existing.get().getId());
            helper.update(provider);
            return provider;
        }
        return helper.insert(provider).getResult().orElse(provider);
    }

    public boolean delete(String tenantId, String providerId) {
        return helper.bulkDelete(
                QueryFilter.eq(TenantIdentityProviderProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(TenantIdentityProviderProperties.PROVIDER_ID, providerId)))
                .getAffectedCount() > 0;
    }
}
