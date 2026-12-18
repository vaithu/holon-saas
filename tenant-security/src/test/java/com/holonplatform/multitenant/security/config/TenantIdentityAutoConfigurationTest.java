package com.holonplatform.multitenant.security.config;

import com.holonplatform.multitenant.audit.TenantAuditService;
import com.holonplatform.multitenant.permissions.audit.TenantAccessChangeEvent;
import com.holonplatform.multitenant.permissions.audit.TenantAccessChangeType;
import com.holonplatform.multitenant.security.apikey.InMemoryTenantApiKeyStore;
import com.holonplatform.multitenant.security.apikey.TenantApiKeyAuthenticationFilter;
import com.holonplatform.multitenant.security.apikey.TenantApiKeyService;
import com.holonplatform.multitenant.security.apikey.TenantApiKeyStore;
import com.holonplatform.multitenant.security.audit.IdentityAuditPublisher;
import com.holonplatform.multitenant.security.audit.TenantAuditIdentityAuditListener;
import com.holonplatform.multitenant.security.idp.TenantIdentityProviderRegistry;
import com.holonplatform.multitenant.security.idp.TenantIdentityProviderService;
import com.holonplatform.multitenant.security.mfa.MfaStepUpService;
import com.holonplatform.multitenant.security.mfa.TenantMfaService;
import com.holonplatform.multitenant.security.mfa.TenantMfaStore;
import com.holonplatform.multitenant.security.session.InMemoryTenantSessionRegistry;
import com.holonplatform.multitenant.security.session.TenantAccessChangeSessionRevocationListener;
import com.holonplatform.multitenant.security.session.TenantSession;
import com.holonplatform.multitenant.security.session.TenantSessionRegistry;
import com.holonplatform.multitenant.security.session.TenantSessionRevocationHooks;
import com.holonplatform.multitenant.security.session.TenantSessionValidationFilter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Tests {@link TenantIdentityAutoConfiguration}: bean registration, store selection, the
 * property-driven opt-outs and the optional tenant-audit bridge.
 */
class TenantIdentityAutoConfigurationTest {

    /**
     * All stores are forced to MEMORY so the context does not need a Holon {@code Datastore}.
     */
    private final WebApplicationContextRunner contextRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TenantIdentityAutoConfiguration.class))
            .withPropertyValues(
                    "holon.tenant.identity.api-key.store=memory",
                    "holon.tenant.identity.session.store=memory",
                    "holon.tenant.identity.mfa.store=memory",
                    "holon.tenant.identity.identity-provider.store=memory");

    @Test
    void registersTheFullIdentityPlatform() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(IdentityAuditPublisher.class);
            assertThat(context).hasSingleBean(TenantApiKeyStore.class);
            assertThat(context).hasSingleBean(TenantApiKeyService.class);
            assertThat(context).hasSingleBean(TenantSessionRegistry.class);
            assertThat(context).hasSingleBean(TenantSessionRevocationHooks.class);
            assertThat(context).hasSingleBean(TenantAccessChangeSessionRevocationListener.class);
            assertThat(context).hasSingleBean(TenantMfaStore.class);
            assertThat(context).hasSingleBean(TenantMfaService.class);
            assertThat(context).hasSingleBean(MfaStepUpService.class);
            assertThat(context).hasSingleBean(TenantIdentityProviderRegistry.class);
            assertThat(context).hasSingleBean(TenantIdentityProviderService.class);

            // store=MEMORY must pick the non-persistent implementations
            assertThat(context.getBean(TenantApiKeyStore.class)).isInstanceOf(InMemoryTenantApiKeyStore.class);
            assertThat(context.getBean(TenantSessionRegistry.class))
                    .isInstanceOf(InMemoryTenantSessionRegistry.class);
        });
    }

    @Test
    void registersBothFiltersWithTheDocumentedOrdering() {
        contextRunner.run(context -> {
            FilterRegistrationBean<?> apiKeyRegistration = context.getBean(
                    "tenantApiKeyAuthenticationFilterRegistration", FilterRegistrationBean.class);
            FilterRegistrationBean<?> sessionRegistration = context.getBean(
                    "tenantSessionValidationFilterRegistration", FilterRegistrationBean.class);

            // API keys authenticate before the session filter validates the resulting session.
            assertThat(apiKeyRegistration.getOrder()).isEqualTo(-80);
            assertThat(sessionRegistration.getOrder()).isEqualTo(-70);
            assertThat(apiKeyRegistration.getFilter()).isInstanceOf(TenantApiKeyAuthenticationFilter.class);
            assertThat(sessionRegistration.getFilter()).isInstanceOf(TenantSessionValidationFilter.class);
            assertThat(apiKeyRegistration.getUrlPatterns()).containsExactly("/*");
        });
    }

    @Test
    void filterOrdersAreConfigurable() {
        contextRunner
                .withPropertyValues(
                        "holon.tenant.identity.api-key.filter-order=-200",
                        "holon.tenant.identity.session.filter-order=-150")
                .run(context -> {
                    FilterRegistrationBean<?> apiKeyRegistration = context.getBean(
                            "tenantApiKeyAuthenticationFilterRegistration", FilterRegistrationBean.class);
                    FilterRegistrationBean<?> sessionRegistration = context.getBean(
                            "tenantSessionValidationFilterRegistration", FilterRegistrationBean.class);
                    assertThat(apiKeyRegistration.getOrder()).isEqualTo(-200);
                    assertThat(sessionRegistration.getOrder()).isEqualTo(-150);
                });
    }

    @Test
    void apiKeyFilterCanBeDisabledByProperty() {
        contextRunner
                .withPropertyValues("holon.tenant.identity.api-key.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean("tenantApiKeyAuthenticationFilterRegistration");
                    // The service and store are still available for programmatic use.
                    assertThat(context).hasSingleBean(TenantApiKeyService.class);
                });
    }

    @Test
    void sessionFilterCanBeDisabledByProperty() {
        contextRunner
                .withPropertyValues("holon.tenant.identity.session.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean("tenantSessionValidationFilterRegistration");
                    assertThat(context).hasSingleBean(TenantSessionRegistry.class);
                });
    }

    @Test
    void mfaBeansAreAbsentWhenMfaIsDisabled() {
        contextRunner
                .withPropertyValues("holon.tenant.identity.mfa.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(TenantMfaStore.class);
                    assertThat(context).doesNotHaveBean(TenantMfaService.class);
                    assertThat(context).doesNotHaveBean(MfaStepUpService.class);
                });
    }

    @Test
    void datastoreStoreWithoutADatastoreFailsAtStartup() {
        // Choosing DATASTORE explicitly must fail loudly instead of silently degrading to an
        // in-memory store that loses every API key on restart.
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(TenantIdentityAutoConfiguration.class))
                .withPropertyValues("holon.tenant.identity.api-key.store=datastore")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .hasRootCauseMessage(
                                    "holon.tenant.identity.api-key.store=DATASTORE requires a Holon Datastore bean");
                });
    }

    @Test
    void membershipChangeEventsRevokeUserSessionsThroughTheListener() {
        contextRunner.run(context -> {
            TenantSessionRegistry registry = context.getBean(TenantSessionRegistry.class);
            Instant now = Instant.now();
            registry.register(TenantSession.create("s1", "acme", "u1", now,
                    now.plusSeconds(3600), "127.0.0.1", "test-agent"));
            assertThat(registry.isActive("s1")).isTrue();

            context.publishEvent(new TenantAccessChangeEvent(this, "acme",
                    TenantAccessChangeType.USER_SUSPENDED, "u1", "suspended", "admin@acme.com"));

            assertThat(registry.isActive("s1")).isFalse();
        });
    }

    @Test
    void autoConfiguredBeansBackOffWhenTheApplicationProvidesItsOwn() {
        contextRunner
                .withUserConfiguration(CustomStoreConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(TenantApiKeyStore.class))
                            .isSameAs(CustomStoreConfiguration.CUSTOM_STORE);
                    // The service must be built on top of the application's store.
                    assertThat(context).hasSingleBean(TenantApiKeyService.class);
                });
    }

    @Test
    void auditBridgeIsRegisteredOnlyWhenATenantAuditServiceBeanExists() {
        // Without the bean, nothing bridges identity events into the audit log.
        contextRunner.run(context -> assertThat(context)
                .doesNotHaveBean(TenantAuditIdentityAuditListener.class));

        contextRunner
                .withUserConfiguration(TenantAuditConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(TenantAuditIdentityAuditListener.class);
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomStoreConfiguration {

        static final TenantApiKeyStore CUSTOM_STORE = mock(TenantApiKeyStore.class);

        @Bean
        TenantApiKeyStore tenantApiKeyStore() {
            return CUSTOM_STORE;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class TenantAuditConfiguration {

        @Bean
        TenantAuditService tenantAuditService() {
            return mock(TenantAuditService.class);
        }
    }
}
