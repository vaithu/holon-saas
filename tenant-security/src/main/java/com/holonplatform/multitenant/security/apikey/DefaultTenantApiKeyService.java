package com.holonplatform.multitenant.security.apikey;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;
import com.holonplatform.multitenant.security.TenantSecurityException;
import com.holonplatform.multitenant.security.audit.CurrentActor;
import com.holonplatform.multitenant.security.audit.IdentityAuditAction;
import com.holonplatform.multitenant.security.audit.IdentityAuditPublisher;

import java.time.Clock;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Default {@link TenantApiKeyService}.
 *
 * <p>Every method validates the caller-supplied tenant id against the bound
 * {@link TenantContext}. Mutating and listing management operations are additionally guarded by
 * {@code @RequiresPermission({"API_KEY_MANAGE", "ADMIN"})} so a plain tenant member cannot mint,
 * rotate, revoke or enumerate service credentials. Authentication and last-used tracking are
 * deliberately left unguarded: they are executed by the request filter before/independently of a
 * user permission context and must not depend on the permission service being active.
 */
public class DefaultTenantApiKeyService implements TenantApiKeyService {

    private final TenantApiKeyStore store;
    private final Clock clock;
    private final IdentityAuditPublisher auditPublisher;

    public DefaultTenantApiKeyService(TenantApiKeyStore store) {
        this(store, Clock.systemUTC(), null);
    }

    public DefaultTenantApiKeyService(TenantApiKeyStore store, Clock clock,
                                      IdentityAuditPublisher auditPublisher) {
        this.store = Objects.requireNonNull(store, "store must not be null");
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.auditPublisher = auditPublisher;
    }

    @Override
    @RequiresPermission({"API_KEY_MANAGE", "ADMIN"})
    public ApiKeyCreated create(String tenantId, String name, String serviceAccount,
                                Set<String> scopes, Instant expiresAt) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(name, "name must not be null");
        if (name.isBlank()) {
            throw new IllegalArgumentException("API key name must not be blank");
        }
        TenantContext.requireMatchingTenant(tenantId);

        if (expiresAt != null && !expiresAt.isAfter(clock.instant())) {
            throw new IllegalArgumentException("API key expiry must be in the future");
        }

        Set<String> normalizedScopes = normalizeScopes(scopes);
        String prefix = allocatePrefix(tenantId);
        String secret = ApiKeyToken.newSecret();
        String token = ApiKeyToken.format(tenantId, prefix, secret);

        TenantApiKey apiKey = new TenantApiKey(
                tenantId, prefix, serviceAccount, name,
                ApiKeyToken.hashSecret(secret), normalizedScopes,
                clock.instant(), CurrentActor.name(), expiresAt);
        TenantApiKey saved = store.save(apiKey);

        publish(tenantId, IdentityAuditAction.API_KEY_CREATED, prefix,
                "Created API key '" + name + "'" + (serviceAccount != null ? " for service account '"
                        + serviceAccount + "'" : ""));
        return new ApiKeyCreated(saved, token);
    }

    @Override
    @RequiresPermission({"API_KEY_MANAGE", "ADMIN"})
    public List<TenantApiKey> list(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        return store.findByTenant(tenantId);
    }

    @Override
    @RequiresPermission({"API_KEY_MANAGE", "ADMIN"})
    public Optional<TenantApiKey> find(String tenantId, String prefix) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(prefix, "prefix must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        return store.findByPrefix(tenantId, prefix);
    }

    @Override
    @RequiresPermission({"API_KEY_MANAGE", "ADMIN"})
    public ApiKeyCreated rotate(String tenantId, String prefix) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(prefix, "prefix must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        TenantApiKey existing = store.findByPrefix(tenantId, prefix)
                .orElseThrow(() -> new TenantSecurityException("Unknown API key prefix for tenant"));
        if (existing.isRevoked()) {
            throw new TenantSecurityException("Cannot rotate a revoked API key");
        }

        String newPrefix = allocatePrefix(tenantId);
        String newSecret = ApiKeyToken.newSecret();
        existing.setPrefix(newPrefix);
        existing.setSecretHash(ApiKeyToken.hashSecret(newSecret));
        existing.setLastUsedAt(null);
        TenantApiKey saved = store.save(existing);

        publish(tenantId, IdentityAuditAction.API_KEY_ROTATED, newPrefix,
                "Rotated API key '" + existing.getName() + "' (previous prefix " + prefix + ")");
        return new ApiKeyCreated(saved, ApiKeyToken.format(tenantId, newPrefix, newSecret));
    }

    @Override
    @RequiresPermission({"API_KEY_MANAGE", "ADMIN"})
    public boolean revoke(String tenantId, String prefix) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(prefix, "prefix must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        boolean revoked = store.revoke(tenantId, prefix, clock.instant());
        if (revoked) {
            publish(tenantId, IdentityAuditAction.API_KEY_REVOKED, prefix,
                    "Revoked API key with prefix " + prefix);
        }
        return revoked;
    }

    @Override
    public boolean touchLastUsed(String tenantId, String prefix) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(prefix, "prefix must not be null");
        return store.touchLastUsed(tenantId, prefix, clock.instant());
    }

    @Override
    public Optional<TenantApiKey> authenticate(String tenantId, String prefix, String secret, Instant at) {
        if (tenantId == null || prefix == null || secret == null) {
            return Optional.empty();
        }
        Instant now = at != null ? at : clock.instant();
        Optional<TenantApiKey> found = store.findByPrefix(tenantId, prefix);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        TenantApiKey key = found.get();
        if (!key.getPrefix().equals(prefix)) {
            return Optional.empty();
        }
        if (!ApiKeyToken.secretMatches(secret, key.getSecretHash())) {
            return Optional.empty();
        }
        if (!key.isUsable(now)) {
            return Optional.empty();
        }
        return Optional.of(key);
    }

    private String allocatePrefix(String tenantId) {
        for (int attempt = 0; attempt < 5; attempt++) {
            String candidate = ApiKeyToken.newVisiblePrefix();
            if (store.findByPrefix(tenantId, candidate).isEmpty()) {
                return candidate;
            }
        }
        throw new IllegalStateException("Could not allocate a unique API key prefix");
    }

    private static Set<String> normalizeScopes(Set<String> scopes) {
        if (scopes == null || scopes.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String scope : scopes) {
            if (scope == null || scope.isBlank()) {
                throw new IllegalArgumentException("API key scope must not be blank");
            }
            String trimmed = scope.trim();
            if (trimmed.indexOf(',') >= 0) {
                // Scopes are persisted as a comma-separated text column.
                throw new IllegalArgumentException("API key scope must not contain a comma: " + scope);
            }
            normalized.add(trimmed);
        }
        return Collections.unmodifiableSet(normalized);
    }

    private void publish(String tenantId, IdentityAuditAction action, String prefix, String description) {
        if (auditPublisher != null) {
            auditPublisher.publish(tenantId, action, CurrentActor.name(), "ApiKey", prefix, description);
        }
    }
}
