package com.holonplatform.multitenant.security.idp;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.TenantFeature;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.exception.TenantMismatchException;
import com.holonplatform.multitenant.security.TenantFeatureNotEnabledException;
import com.holonplatform.multitenant.security.audit.IdentityAuditAction;
import com.holonplatform.multitenant.security.audit.IdentityAuditEvent;
import com.holonplatform.multitenant.security.testing.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests {@link TenantIdentityProviderService}: the SSO feature gate, audit trail and
 * timestamp handling of the per-tenant identity-provider extension point.
 */
class TenantIdentityProviderServiceTest {

    private MutableClock clock;
    private InMemoryTenantIdentityProviderRegistry registry;
    private List<IdentityAuditEvent> published;
    private TenantIdentityProviderService service;
    private TenantDetailsLoader loader;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-04-01T09:00:00Z"));
        registry = new InMemoryTenantIdentityProviderRegistry();
        published = new ArrayList<>();
        loader = mock(TenantDetailsLoader.class);
        service = new TenantIdentityProviderService(registry, loader, published::add, clock);
    }

    @AfterEach
    void clearTenantContext() {
        TenantContext.clear();
    }

    private void bindTenant(String tenantId, TenantFeature... features) {
        TenantDetails.Builder builder = TenantDetails.builder(tenantId);
        for (TenantFeature feature : features) {
            builder.feature(feature);
        }
        TenantContext.set(builder.build());
    }

    private TenantIdentityProvider provider(String tenantId) {
        return TenantIdentityProvider.builder(tenantId, "okta-main", IdentityProviderType.OIDC)
                .displayName("Okta")
                .issuerUrl("https://acme.okta.com")
                .clientId("acme-client")
                // Only a reference is stored; the secret itself must never reach the tenant schema.
                .clientSecretReference("secret://acme/okta-client-secret")
                .scopes(Set.of("openid", "email"))
                .build();
    }

    // -------------------------------------------------------------------------
    // SSO gate
    // -------------------------------------------------------------------------

    @Test
    void configureStoresProviderWhenTenantHasSsoFeature() {
        bindTenant("acme", TenantFeature.SSO);

        TenantIdentityProvider saved = service.configure(provider("acme"));

        assertThat(saved.getCreatedAt()).isEqualTo(clock.instant());
        assertThat(saved.getUpdatedAt()).isEqualTo(clock.instant());
        // Scopes are stored sorted, so the persisted string is stable regardless of the order the
        // caller's Set happens to iterate in.
        assertThat(saved.getScopes()).isEqualTo("email,openid");
        assertThat(saved.scopeSet()).containsExactlyInAnyOrder("openid", "email");
        assertThat(saved.getClientSecretReference()).isEqualTo("secret://acme/okta-client-secret");

        assertThat(registry.find("acme", "okta-main")).isPresent();
        assertThat(published).singleElement().satisfies(event -> {
            assertThat(event.getTenantId()).isEqualTo("acme");
            assertThat(event.getAction()).isEqualTo(IdentityAuditAction.IDENTITY_PROVIDER_CONFIGURED);
            assertThat(event.getResourceType()).isEqualTo("IdentityProvider");
            assertThat(event.getResourceId()).isEqualTo("okta-main");
        });
    }

    @Test
    void configureIsRefusedAndStoresNothingWithoutSsoFeature() {
        // FAIL CLOSED: a FREE tenant (no SSO) must not be able to persist a provider record.
        bindTenant("acme");

        assertThatThrownBy(() -> service.configure(provider("acme")))
                .isInstanceOf(TenantFeatureNotEnabledException.class)
                .satisfies(e -> assertThat(((TenantFeatureNotEnabledException) e).getFeature())
                        .isEqualTo(TenantFeature.SSO));

        assertThat(registry.list("acme")).isEmpty();
        assertThat(published).isEmpty();
    }

    @Test
    void readsAreGatedBySsoFeature() {
        bindTenant("acme");

        assertThatThrownBy(() -> service.listProviders("acme"))
                .isInstanceOf(TenantFeatureNotEnabledException.class);
        assertThatThrownBy(() -> service.findProvider("acme", "okta-main"))
                .isInstanceOf(TenantFeatureNotEnabledException.class);
        assertThatThrownBy(() -> service.remove("acme", "okta-main"))
                .isInstanceOf(TenantFeatureNotEnabledException.class);
    }

    @Test
    void ssoIsIncludedByThePlanWithoutAnExplicitFeatureGrant() {
        // ENTERPRISE includes every TenantFeature by default, so the plan alone must satisfy the gate.
        TenantDetails enterprise = TenantDetails.builder("acme")
                .plan(TenantPlan.ENTERPRISE)
                .build();
        TenantContext.set(enterprise);

        assertThat(service.isSsoEnabled("acme")).isTrue();
        assertThat(service.listProviders("acme")).isEmpty();
    }

    @Test
    void nonThrowingCheckReportsFalseWhenNoTenantDetailsCanBeResolved() {
        // No context bound and the loader knows nothing: report false rather than throwing, so a
        // UI can hide SSO without turning a missing tenant into a 500.
        when(loader.load("acme")).thenReturn(null);

        assertThat(service.isSsoEnabled("acme")).isFalse();
        assertThat(service.isSsoEnabled(null)).isFalse();
    }

    @Test
    void tenantDetailsAreLoadedFromTheLoaderWhenNoContextIsBound() {
        when(loader.load("acme")).thenReturn(
                TenantDetails.builder("acme").feature(TenantFeature.SSO).build());

        assertThat(service.isSsoEnabled("acme")).isTrue();
        assertThat(service.listProviders("acme")).isEmpty();
    }

    @Test
    void requireSsoEnabledFailsClosedWhenTenantCannotBeResolved() {
        when(loader.load("ghost")).thenThrow(new IllegalStateException("boom"));

        assertThatThrownBy(() -> service.requireSsoEnabled("ghost"))
                .isInstanceOf(TenantFeatureNotEnabledException.class);
    }

    @Test
    void crossTenantAccessIsRejectedBeforeTheFeatureCheck() {
        bindTenant("acme", TenantFeature.SSO);

        assertThatThrownBy(() -> service.listProviders("other"))
                .isInstanceOf(TenantMismatchException.class);
    }

    // -------------------------------------------------------------------------
    // CRUD + timestamps
    // -------------------------------------------------------------------------

    @Test
    void configuringAnExistingProviderPreservesCreatedAtAndBumpsUpdatedAt() {
        bindTenant("acme", TenantFeature.SSO);
        service.configure(provider("acme"));
        clock.advance(Duration.ofMinutes(5));

        TenantIdentityProvider update = TenantIdentityProvider
                .builder("acme", "okta-main", IdentityProviderType.OIDC)
                .displayName("Okta (renamed)")
                .build();
        TenantIdentityProvider saved = service.configure(update);

        assertThat(saved.getCreatedAt()).isEqualTo(Instant.parse("2026-04-01T09:00:00Z"));
        assertThat(saved.getUpdatedAt()).isEqualTo(clock.instant());
        assertThat(registry.list("acme")).hasSize(1);
        assertThat(registry.find("acme", "okta-main").orElseThrow().getDisplayName())
                .isEqualTo("Okta (renamed)");
        assertThat(published).hasSize(2);
    }

    @Test
    void configureValidatesProviderIdAndType() {
        bindTenant("acme", TenantFeature.SSO);

        TenantIdentityProvider blankId = TenantIdentityProvider
                .builder("acme", " ", IdentityProviderType.SAML).build();
        assertThatThrownBy(() -> service.configure(blankId))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("providerId");

        TenantIdentityProvider noType = new TenantIdentityProvider();
        noType.setTenantId("acme");
        noType.setProviderId("saml-main");
        assertThatThrownBy(() -> service.configure(noType))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("type");
    }

    @Test
    void removingAProviderIsAuditedOnlyWhenSomethingWasDeleted() {
        bindTenant("acme", TenantFeature.SSO);
        service.configure(provider("acme"));

        assertThat(service.remove("acme", "missing")).isFalse();
        assertThat(published).hasSize(1);

        assertThat(service.remove("acme", "okta-main")).isTrue();
        assertThat(registry.list("acme")).isEmpty();
        assertThat(published).hasSize(2);
        assertThat(published.get(1).getAction())
                .isEqualTo(IdentityAuditAction.IDENTITY_PROVIDER_REMOVED);
    }

    @Test
    void registryDoesNotLeakProvidersAcrossTenants() {
        bindTenant("acme", TenantFeature.SSO);
        service.configure(provider("acme"));

        assertThat(registry.list("umbrella")).isEmpty();
        assertThat(registry.find("umbrella", "okta-main")).isEmpty();
        // Same provider id under a different tenant is a distinct record, not an overwrite.
        assertThat(registry.save(TenantIdentityProvider
                .builder("umbrella", "okta-main", IdentityProviderType.OIDC).build()).getTenantId())
                .isEqualTo("umbrella");
        assertThat(registry.find("acme", "okta-main")).isPresent();
    }
}
