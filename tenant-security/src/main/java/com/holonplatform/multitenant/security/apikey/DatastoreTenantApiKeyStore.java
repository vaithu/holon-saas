package com.holonplatform.multitenant.security.apikey;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * {@link TenantApiKeyStore} backed by a Holon {@code Datastore} (JPA/Hibernate).
 */
public class DatastoreTenantApiKeyStore implements TenantApiKeyStore {

    private final TenantApiKeyDatastoreHelper helper;

    public DatastoreTenantApiKeyStore(TenantApiKeyDatastoreHelper helper) {
        this.helper = helper;
    }

    @Override
    public Optional<TenantApiKey> findByPrefix(String tenantId, String prefix) {
        return helper.findByPrefix(tenantId, prefix);
    }

    @Override
    public List<TenantApiKey> findByTenant(String tenantId) {
        return helper.findByTenant(tenantId);
    }

    @Override
    public TenantApiKey save(TenantApiKey key) {
        if (key.getId() != null) {
            // Rotated or edited entity loaded earlier: update in place (its prefix may have
            // changed, so a lookup by the new prefix would otherwise miss the existing row).
            helper.update(key);
            return key;
        }
        Optional<TenantApiKey> existing = helper.findByPrefix(key.getTenantId(), key.getPrefix());
        if (existing.isPresent() && existing.get().getId() != null) {
            key.setId(existing.get().getId());
            helper.update(key);
            return key;
        }
        return helper.insert(key);
    }

    @Override
    public boolean revoke(String tenantId, String prefix, Instant revokedAt) {
        return helper.revoke(tenantId, prefix, revokedAt);
    }

    @Override
    public boolean touchLastUsed(String tenantId, String prefix, Instant at) {
        return helper.touchLastUsed(tenantId, prefix, at);
    }
}
