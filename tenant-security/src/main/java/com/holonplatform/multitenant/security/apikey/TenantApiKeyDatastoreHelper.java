package com.holonplatform.multitenant.security.apikey;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.core.datastore.beans.BeanDatastoreHelper;
import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.multitenant.config.TenantCoreBeanPropertyFix;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Holon Datastore helper for {@link TenantApiKey}.
 *
 * <p>Bulk updates use the typed {@code set(Property, value)} overload: the by-name overload binds
 * a String and Hibernate rejects it for temporal columns.
 */
public class TenantApiKeyDatastoreHelper {

    private final BeanDatastoreHelper<TenantApiKey> helper;

    public TenantApiKeyDatastoreHelper(Datastore datastore) {
        TenantCoreBeanPropertyFix.ensureRegistered();
        this.helper = BeanDatastoreHelper.of(datastore, TenantApiKey.class);
    }

    public Optional<TenantApiKey> findByPrefix(String tenantId, String prefix) {
        try (Stream<TenantApiKey> results = helper.findTop(1,
                QueryFilter.eq(TenantApiKeyProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(TenantApiKeyProperties.PREFIX, prefix)))) {
            return results.findFirst();
        }
    }

    public List<TenantApiKey> findByTenant(String tenantId) {
        try (Stream<TenantApiKey> results = helper.findAll(
                QueryFilter.eq(TenantApiKeyProperties.TENANT_ID, tenantId))) {
            return results.toList();
        }
    }

    public TenantApiKey insert(TenantApiKey key) {
        return helper.insert(key).getResult().orElse(key);
    }

    public void update(TenantApiKey key) {
        helper.update(key);
    }

    public boolean revoke(String tenantId, String prefix, Instant revokedAt) {
        long updated = helper.bulkUpdate(
                        QueryFilter.eq(TenantApiKeyProperties.TENANT_ID, tenantId)
                                .and(QueryFilter.eq(TenantApiKeyProperties.PREFIX, prefix)))
                .set(TenantApiKeyProperties.REVOKED_AT, revokedAt)
                .execute()
                .getAffectedCount();
        return updated > 0;
    }

    public boolean touchLastUsed(String tenantId, String prefix, Instant at) {
        long updated = helper.bulkUpdate(
                        QueryFilter.eq(TenantApiKeyProperties.TENANT_ID, tenantId)
                                .and(QueryFilter.eq(TenantApiKeyProperties.PREFIX, prefix)))
                .set(TenantApiKeyProperties.LAST_USED_AT, at)
                .execute()
                .getAffectedCount();
        return updated > 0;
    }
}
