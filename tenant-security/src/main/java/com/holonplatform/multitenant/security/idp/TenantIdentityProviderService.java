package com.holonplatform.multitenant.security.idp;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.TenantFeature;
import com.holonplatform.multitenant.security.TenantFeatureNotEnabledException;
import com.holonplatform.multitenant.security.audit.CurrentActor;
import com.holonplatform.multitenant.security.audit.IdentityAuditAction;
import com.holonplatform.multitenant.security.audit.IdentityAuditPublisher;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Configures and reads per-tenant identity providers, enforcing {@link TenantFeature#SSO}.
 *
 * <h2>Fail-closed SSO gating</h2>
 * <p>Every read and write requires the tenant to have the {@code SSO} feature (either granted
 * explicitly on {@link TenantDetails#features()} or included in its {@link
 * com.holonplatform.multitenant.TenantPlan}). When no tenant details can be resolved the attempt
 * throws {@link TenantFeatureNotEnabledException} rather than falling back to "allowed".
 *
 * <p>This class deliberately stops at configuration: it does not implement an OIDC/SAML client.
 * An application's SSO integration injects this service (or the {@link
 * TenantIdentityProviderRegistry} after its own feature check) to obtain the provider settings.
 */
public class TenantIdentityProviderService {

    private final TenantIdentityProviderRegistry registry;
    private final TenantDetailsLoader tenantDetailsLoader;
    private final IdentityAuditPublisher auditPublisher;
    private final Clock clock;

    public TenantIdentityProviderService(TenantIdentityProviderRegistry registry) {
        this(registry, null, null, Clock.systemUTC());
    }

    public TenantIdentityProviderService(TenantIdentityProviderRegistry registry,
                                         TenantDetailsLoader tenantDetailsLoader,
                                         IdentityAuditPublisher auditPublisher,
                                         Clock clock) {
        this.registry = Objects.requireNonNull(registry, "registry must not be null");
        this.tenantDetailsLoader = tenantDetailsLoader;
        this.auditPublisher = auditPublisher;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    public List<TenantIdentityProvider> listProviders(String tenantId) {
        requireSsoEnabled(tenantId);
        return registry.list(tenantId);
    }

    public Optional<TenantIdentityProvider> findProvider(String tenantId, String providerId) {
        requireSsoEnabled(tenantId);
        Objects.requireNonNull(providerId, "providerId must not be null");
        return registry.find(tenantId, providerId);
    }

    /**
     * Inserts or updates a provider configuration, gated on tenant SSO entitlement and PATCHed
     * (created-at preserved) when the provider already exists.
     */
    public TenantIdentityProvider configure(TenantIdentityProvider provider) {
        Objects.requireNonNull(provider, "provider must not be null");
        String tenantId = provider.getTenantId();
        requireSsoEnabled(tenantId);
        if (provider.getProviderId() == null || provider.getProviderId().isBlank()) {
            throw new IllegalArgumentException("providerId must not be blank");
        }
        if (provider.getType() == null) {
            throw new IllegalArgumentException("provider type must not be null");
        }
        Instant now = clock.instant();
        Optional<TenantIdentityProvider> existing = registry.find(tenantId, provider.getProviderId());
        if (existing.isPresent()) {
            provider.setId(existing.get().getId());
            provider.setCreatedAt(existing.get().getCreatedAt() != null
                    ? existing.get().getCreatedAt() : now);
        } else {
            provider.setCreatedAt(now);
        }
        provider.setUpdatedAt(now);
        TenantIdentityProvider saved = registry.save(provider);

        if (auditPublisher != null) {
            auditPublisher.publish(tenantId, IdentityAuditAction.IDENTITY_PROVIDER_CONFIGURED,
                    CurrentActor.name(), "IdentityProvider", provider.getProviderId(),
                    "Configured " + provider.getType() + " identity provider '"
                            + provider.getProviderId() + "'");
        }
        return saved;
    }

    public boolean remove(String tenantId, String providerId) {
        requireSsoEnabled(tenantId);
        Objects.requireNonNull(providerId, "providerId must not be null");
        boolean removed = registry.delete(tenantId, providerId);
        if (removed && auditPublisher != null) {
            auditPublisher.publish(tenantId, IdentityAuditAction.IDENTITY_PROVIDER_REMOVED,
                    CurrentActor.name(), "IdentityProvider", providerId,
                    "Removed identity provider '" + providerId + "'");
        }
        return removed;
    }

    /** Non-throwing feature check, used to hide SSO UI when the tenant is not entitled. */
    public boolean isSsoEnabled(String tenantId) {
        if (tenantId == null) {
            return false;
        }
        TenantDetails tenant = resolveTenantForGate(tenantId);
        return tenant != null && tenant.hasFeature(TenantFeature.SSO);
    }

    /**
     * Throws {@link TenantFeatureNotEnabledException} unless the tenant has {@code SSO} enabled.
     */
    public void requireSsoEnabled(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantDetails tenant = resolveTenantForGate(tenantId);
        if (tenant == null || !tenant.hasFeature(TenantFeature.SSO)) {
            throw new TenantFeatureNotEnabledException(TenantFeature.SSO);
        }
    }

    /**
     * Resolves the tenant the feature gate applies to.
     *
     * <p>When a tenant is bound it must match the requested id: a caller may not gate on another
     * workspace's entitlements, which {@link TenantContext#requireMatchingTenant(String)} rejects
     * with {@code TenantMismatchException}.
     *
     * <p>When nothing is bound, the caller is asking before a tenant context exists — the sign-in
     * page asks whether a workspace offers SSO before anyone has signed in — so the tenant is
     * resolved through the {@link TenantDetailsLoader} instead of being refused. That is not a
     * hole in the guard: the loader is the framework's own source of tenant details, and a tenant
     * that cannot be resolved yields {@code null}, which both gates treat as "not entitled".
     */
    private TenantDetails resolveTenantForGate(String tenantId) {
        if (TenantContext.peekTenantId() != null) {
            TenantContext.requireMatchingTenant(tenantId);
        }
        return resolveTenant(tenantId);
    }

    private TenantDetails resolveTenant(String tenantId) {
        Optional<TenantDetails> bound = TenantContext.get()
                .filter(tenant -> tenant.tenantId().equals(tenantId));
        if (bound.isPresent()) {
            return bound.get();
        }
        if (tenantDetailsLoader == null) {
            return null;
        }
        try {
            return tenantDetailsLoader.load(tenantId);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
