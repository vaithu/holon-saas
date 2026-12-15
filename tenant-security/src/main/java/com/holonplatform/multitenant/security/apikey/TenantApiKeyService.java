package com.holonplatform.multitenant.security.apikey;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Tenant-scoped API key / service account lifecycle and authentication.
 *
 * <h2>Fail-closed semantics</h2>
 * <p>{@link #authenticate(String, String, String, Instant)} returns {@link Optional#empty()} for
 * an unknown prefix, a wrong secret, an expired key and a revoked key alike. Callers (notably
 * {@link TenantApiKeyAuthenticationFilter}) must treat every empty result as a refused
 * authentication, never as "anonymous".
 *
 * <h2>Scopes are permissions</h2>
 * <p>Scopes are plain permission strings (for example {@code "AUDIT_VIEW"} or
 * {@code "customer-details:READ"}). The authentication filter grants exactly those permission
 * names as Spring Security authorities — no role prefix and no wildcard expansion — so a key can
 * never hold more authority than its explicit scope set.
 */
public interface TenantApiKeyService {

    /**
     * Creates a new API key. The returned token is the only copy of the secret.
     */
    ApiKeyCreated create(String tenantId, String name, String serviceAccount,
                         Set<String> scopes, Instant expiresAt);

    /** Lists all keys (including revoked/expired ones) for a tenant. Secrets are never returned. */
    List<TenantApiKey> list(String tenantId);

    Optional<TenantApiKey> find(String tenantId, String prefix);

    /**
     * Rotates a key: generates a new prefix and secret for the same key record. The previous
     * token stops working immediately (no grace period).
     */
    ApiKeyCreated rotate(String tenantId, String prefix);

    /** Revokes a key. Returns {@code true} only if this call changed a live key to revoked. */
    boolean revoke(String tenantId, String prefix);

    /** Records last use of a key; best-effort and never affects authentication. */
    boolean touchLastUsed(String tenantId, String prefix);

    /**
     * Verifies a parsed key and returns it only when the secret matches and the key is neither
     * revoked nor expired at {@code at}.
     */
    Optional<TenantApiKey> authenticate(String tenantId, String prefix, String secret, Instant at);
}
