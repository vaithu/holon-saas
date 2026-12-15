package com.holonplatform.multitenant.security.apikey;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Non-persistent {@link TenantApiKeyStore} keyed by {@code tenantId|prefix}.
 *
 * <p>Used as a fallback when no {@code Datastore} bean is configured and as a deterministic store
 * in tests. Keys stored here disappear on restart — acceptable only for development or
 * single-process deployments; production deployments should configure a Datastore so the
 * datastore-backed store is selected.
 */
public class InMemoryTenantApiKeyStore implements TenantApiKeyStore {

    private final Map<String, TenantApiKey> keys = new ConcurrentHashMap<>();

    public InMemoryTenantApiKeyStore() {
    }

    @Override
    public Optional<TenantApiKey> findByPrefix(String tenantId, String prefix) {
        return Optional.ofNullable(keys.get(key(tenantId, prefix)));
    }

    @Override
    public List<TenantApiKey> findByTenant(String tenantId) {
        List<TenantApiKey> result = new ArrayList<>();
        for (Map.Entry<String, TenantApiKey> entry : keys.entrySet()) {
            if (entry.getValue().getTenantId().equals(tenantId)) {
                result.add(entry.getValue());
            }
        }
        return result;
    }

    @Override
    public TenantApiKey save(TenantApiKey apiKey) {
        String newKey = key(apiKey.getTenantId(), apiKey.getPrefix());
        // A rotated key keeps its entity identity but has a new prefix: drop any stale mapping
        // that still points at this same instance so the old prefix cannot resolve the key.
        keys.entrySet().removeIf(entry -> !entry.getKey().equals(newKey)
                && entry.getValue() == apiKey);
        keys.put(newKey, apiKey);
        return apiKey;
    }

    @Override
    public boolean revoke(String tenantId, String prefix, Instant revokedAt) {
        TenantApiKey key = keys.get(key(tenantId, prefix));
        if (key == null || key.isRevoked()) {
            return false;
        }
        key.setRevokedAt(revokedAt);
        return true;
    }

    @Override
    public boolean touchLastUsed(String tenantId, String prefix, Instant at) {
        TenantApiKey key = keys.get(key(tenantId, prefix));
        if (key == null) {
            return false;
        }
        key.setLastUsedAt(at);
        return true;
    }

    private static String key(String tenantId, String prefix) {
        return tenantId + "|" + prefix;
    }
}
