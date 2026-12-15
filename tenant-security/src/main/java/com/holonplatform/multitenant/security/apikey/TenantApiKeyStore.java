package com.holonplatform.multitenant.security.apikey;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Storage SPI for tenant-scoped {@link TenantApiKey} records.
 *
 * <p>Implementations are bound to whatever tenant is active on the calling thread (the
 * tenant-aware datasource routes to that tenant's schema). The default implementation is
 * datastore-backed when a Holon {@code Datastore} bean is present, with an in-memory fallback that
 * is explicitly documented as non-persistent.
 */
public interface TenantApiKeyStore {

    Optional<TenantApiKey> findByPrefix(String tenantId, String prefix);

    List<TenantApiKey> findByTenant(String tenantId);

    /** Inserts a new key or updates an existing one (matched by prefix within the tenant). */
    TenantApiKey save(TenantApiKey key);

    /** Marks a key revoked; returns {@code true} only if a non-revoked key was updated. */
    boolean revoke(String tenantId, String prefix, Instant revokedAt);

    /** Records last use; returns {@code true} if a matching key exists. */
    boolean touchLastUsed(String tenantId, String prefix, Instant at);
}
