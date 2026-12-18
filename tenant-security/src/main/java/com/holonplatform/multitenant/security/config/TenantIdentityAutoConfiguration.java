package com.holonplatform.multitenant.security.config;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.security.apikey.DatastoreTenantApiKeyStore;
import com.holonplatform.multitenant.security.apikey.DefaultTenantApiKeyService;
import com.holonplatform.multitenant.security.apikey.InMemoryTenantApiKeyStore;
import com.holonplatform.multitenant.security.apikey.TenantApiKeyAuthenticationFilter;
import com.holonplatform.multitenant.security.apikey.TenantApiKeyDatastoreHelper;
import com.holonplatform.multitenant.security.apikey.TenantApiKeyService;
import com.holonplatform.multitenant.security.apikey.TenantApiKeyStore;
import com.holonplatform.multitenant.security.audit.ApplicationEventIdentityAuditPublisher;
import com.holonplatform.multitenant.security.audit.IdentityAuditPublisher;
import com.holonplatform.multitenant.security.audit.TenantAuditIdentityAuditListener;
import com.holonplatform.multitenant.security.idp.DatastoreTenantIdentityProviderRegistry;
import com.holonplatform.multitenant.security.idp.InMemoryTenantIdentityProviderRegistry;
import com.holonplatform.multitenant.security.idp.TenantIdentityProviderRegistry;
import com.holonplatform.multitenant.security.idp.TenantIdentityProviderService;
import com.holonplatform.multitenant.security.idp.internal.TenantIdentityProviderDatastoreHelper;
import com.holonplatform.multitenant.security.mfa.DatastoreTenantMfaStore;
import com.holonplatform.multitenant.security.mfa.DefaultMfaStepUpService;
import com.holonplatform.multitenant.security.mfa.DefaultTenantMfaService;
import com.holonplatform.multitenant.security.mfa.InMemoryTenantMfaStore;
import com.holonplatform.multitenant.security.mfa.MfaStepUpService;
import com.holonplatform.multitenant.security.mfa.TenantMfaService;
import com.holonplatform.multitenant.security.mfa.TenantMfaStore;
import com.holonplatform.multitenant.security.mfa.internal.TenantMfaDatastoreHelper;
import com.holonplatform.multitenant.security.session.DatastoreTenantSessionRegistry;
import com.holonplatform.multitenant.security.session.InMemoryTenantSessionRegistry;
import com.holonplatform.multitenant.security.session.TenantAccessChangeSessionRevocationListener;
import com.holonplatform.multitenant.security.session.TenantSessionPolicy;
import com.holonplatform.multitenant.security.session.internal.TenantSessionDatastoreHelper;
import com.holonplatform.multitenant.security.session.TenantSessionRegistry;
import com.holonplatform.multitenant.security.session.TenantSessionRevocationHooks;
import com.holonplatform.multitenant.security.session.TenantSessionValidationFilter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import java.time.Clock;

/**
 * Spring Boot auto-configuration for the identity-platform security slice: API keys / service
 * accounts, tenant session management, TOTP MFA with step-up, per-tenant identity-provider
 * configuration and identity audit events.
 *
 * <h2>Storage selection</h2>
 * <p>Each store uses {@link IdentityStoreMode} (default {@code AUTO}): the datastore-backed
 * implementation is selected whenever a Holon {@code Datastore} bean exists, otherwise an
 * in-memory implementation is used with a warning. Setting {@code store=DATASTORE} makes a missing
 * Datastore a startup failure instead. {@code store=MEMORY} forces the non-persistent fallback
 * (development and tests).
 *
 * <h2>Beans created</h2>
 * <ul>
 *   <li>{@link IdentityAuditPublisher} — publishes {@code IdentityAuditEvent}s; the optional
 *       nested configuration records them through {@code TenantAuditService} when the
 *       tenant-audit module is present.</li>
 *   <li>{@link TenantApiKeyStore}, {@link TenantApiKeyService} and the
 *       {@code tenantApiKeyAuthenticationFilterRegistration} filter (order {@code -80})</li>
 *   <li>{@link TenantSessionRegistry}, {@link TenantSessionRevocationHooks}, the
 *       {@link TenantAccessChangeSessionRevocationListener} (which wires membership-change
 *       events to revocation) and the {@code tenantSessionValidationFilterRegistration} filter
 *       (order {@code -70})</li>
 *   <li>{@link TenantMfaStore}, {@link TenantMfaService} and {@link MfaStepUpService} (all gated
 *       by {@code holon.tenant.identity.mfa.enabled}, default true)</li>
 *   <li>{@link TenantIdentityProviderRegistry} and {@link TenantIdentityProviderService} (SSO
 *       feature gating applied inside the service)</li>
 * </ul>
 *
 * <p>Every bean backs off when the application declares its own bean of the same type.
 */
@AutoConfiguration(afterName = {
        "com.holonplatform.multitenant.security.config.TenantSecurityAutoConfiguration",
        "com.holonplatform.multitenant.audit.config.TenantAuditAutoConfiguration"
})
@EnableConfigurationProperties(TenantIdentityProperties.class)
@Import(TenantSecurityEntityScanRegistrar.class)
public class TenantIdentityAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(TenantIdentityAutoConfiguration.class);

    // -------------------------------------------------------------------------
    // Identity audit
    // -------------------------------------------------------------------------

    @Bean
    @ConditionalOnMissingBean(IdentityAuditPublisher.class)
    public IdentityAuditPublisher identityAuditPublisher(ApplicationEventPublisher eventPublisher) {
        return new ApplicationEventIdentityAuditPublisher(eventPublisher);
    }

    // -------------------------------------------------------------------------
    // API keys / service accounts
    // -------------------------------------------------------------------------

    @Bean
    @ConditionalOnMissingBean(TenantApiKeyStore.class)
    public TenantApiKeyStore tenantApiKeyStore(ObjectProvider<Datastore> datastoreProvider,
                                               TenantIdentityProperties properties) {
        IdentityStoreMode mode = properties.getApiKey().getStore();
        if (mode == IdentityStoreMode.MEMORY) {
            return new InMemoryTenantApiKeyStore();
        }
        Datastore datastore = datastoreProvider.getIfAvailable();
        if (datastore != null) {
            return new DatastoreTenantApiKeyStore(new TenantApiKeyDatastoreHelper(datastore));
        }
        if (mode == IdentityStoreMode.DATASTORE) {
            throw new IllegalStateException(
                    "holon.tenant.identity.api-key.store=DATASTORE requires a Holon Datastore bean");
        }
        log.warn("No Datastore bean available — API keys use an in-memory store and will not "
                + "survive a restart. Configure a Datastore or set store=MEMORY explicitly.");
        return new InMemoryTenantApiKeyStore();
    }

    @Bean
    @ConditionalOnMissingBean(TenantApiKeyService.class)
    public TenantApiKeyService tenantApiKeyService(TenantApiKeyStore store,
                                                   IdentityAuditPublisher auditPublisher) {
        return new DefaultTenantApiKeyService(store, Clock.systemUTC(), auditPublisher);
    }

    @Bean
    @ConditionalOnClass(name = "org.springframework.security.web.SecurityFilterChain")
    @ConditionalOnMissingBean(name = "tenantApiKeyAuthenticationFilterRegistration")
    @ConditionalOnProperty(name = "holon.tenant.identity.api-key.enabled",
            havingValue = "true", matchIfMissing = true)
    public FilterRegistrationBean<TenantApiKeyAuthenticationFilter>
            tenantApiKeyAuthenticationFilterRegistration(
                    TenantApiKeyService apiKeyService,
                    ObjectProvider<TenantDetailsLoader> tenantDetailsLoaderProvider,
                    TenantIdentityProperties properties) {
        TenantApiKeyAuthenticationFilter filter = new TenantApiKeyAuthenticationFilter(
                apiKeyService,
                tenantDetailsLoaderProvider.getIfAvailable(),
                properties.getApiKey().getHeaderName());
        FilterRegistrationBean<TenantApiKeyAuthenticationFilter> registration =
                new FilterRegistrationBean<>(filter);
        registration.setName("tenantApiKeyAuthenticationFilter");
        registration.setOrder(properties.getApiKey().getFilterOrder());
        registration.addUrlPatterns("/*");
        return registration;
    }

    // -------------------------------------------------------------------------
    // Sessions
    // -------------------------------------------------------------------------

    @Bean
    @ConditionalOnMissingBean(TenantSessionRegistry.class)
    public TenantSessionRegistry tenantSessionRegistry(ObjectProvider<Datastore> datastoreProvider,
                                                       TenantIdentityProperties properties) {
        TenantSessionPolicy policy = new TenantSessionPolicy(
                properties.getSession().getIdleTimeout(),
                properties.getSession().getAbsoluteTimeout(),
                properties.getSession().getMaxConcurrentSessionsPerUser());
        IdentityStoreMode mode = properties.getSession().getStore();
        if (mode == IdentityStoreMode.MEMORY) {
            return new InMemoryTenantSessionRegistry(Clock.systemUTC(), policy);
        }
        Datastore datastore = datastoreProvider.getIfAvailable();
        if (datastore != null) {
            return new DatastoreTenantSessionRegistry(
                    new TenantSessionDatastoreHelper(datastore), Clock.systemUTC(), policy);
        }
        if (mode == IdentityStoreMode.DATASTORE) {
            throw new IllegalStateException(
                    "holon.tenant.identity.session.store=DATASTORE requires a Holon Datastore bean");
        }
        log.warn("No Datastore bean available — session registry uses an in-memory store; "
                + "revocations will not propagate across application instances.");
        return new InMemoryTenantSessionRegistry(Clock.systemUTC(), policy);
    }

    @Bean
    @ConditionalOnMissingBean(TenantSessionRevocationHooks.class)
    public TenantSessionRevocationHooks tenantSessionRevocationHooks(
            TenantSessionRegistry registry, IdentityAuditPublisher auditPublisher) {
        return new TenantSessionRevocationHooks(registry, auditPublisher);
    }

    /**
     * Closes the loop between tenant-users' {@code TenantAccessChangeEvent} and session
     * revocation so suspending, removing or re-roling a user ends their live sessions.
     */
    @Bean
    @ConditionalOnMissingBean(TenantAccessChangeSessionRevocationListener.class)
    public TenantAccessChangeSessionRevocationListener tenantAccessChangeSessionRevocationListener(
            TenantSessionRevocationHooks revocationHooks) {
        return new TenantAccessChangeSessionRevocationListener(revocationHooks);
    }

    @Bean
    @ConditionalOnClass(name = "org.springframework.security.web.SecurityFilterChain")
    @ConditionalOnMissingBean(name = "tenantSessionValidationFilterRegistration")
    @ConditionalOnProperty(name = "holon.tenant.identity.session.enabled",
            havingValue = "true", matchIfMissing = true)
    public FilterRegistrationBean<TenantSessionValidationFilter>
            tenantSessionValidationFilterRegistration(TenantSessionRegistry registry,
                                                      TenantIdentityProperties properties) {
        TenantSessionValidationFilter filter = new TenantSessionValidationFilter(
                registry,
                properties.getSession().getFixationPolicy(),
                properties.getSession().getTouchInterval());
        FilterRegistrationBean<TenantSessionValidationFilter> registration =
                new FilterRegistrationBean<>(filter);
        registration.setName("tenantSessionValidationFilter");
        registration.setOrder(properties.getSession().getFilterOrder());
        registration.addUrlPatterns("/*");
        return registration;
    }

    // -------------------------------------------------------------------------
    // MFA (TOTP)
    // -------------------------------------------------------------------------

    @Bean
    @ConditionalOnMissingBean(TenantMfaStore.class)
    @ConditionalOnProperty(name = "holon.tenant.identity.mfa.enabled",
            havingValue = "true", matchIfMissing = true)
    public TenantMfaStore tenantMfaStore(ObjectProvider<Datastore> datastoreProvider,
                                         TenantIdentityProperties properties) {
        IdentityStoreMode mode = properties.getMfa().getStore();
        if (mode == IdentityStoreMode.MEMORY) {
            return new InMemoryTenantMfaStore();
        }
        Datastore datastore = datastoreProvider.getIfAvailable();
        if (datastore != null) {
            return new DatastoreTenantMfaStore(new TenantMfaDatastoreHelper(datastore));
        }
        if (mode == IdentityStoreMode.DATASTORE) {
            throw new IllegalStateException(
                    "holon.tenant.identity.mfa.store=DATASTORE requires a Holon Datastore bean");
        }
        log.warn("No Datastore bean available — MFA enrolments use an in-memory store and will "
                + "not survive a restart.");
        return new InMemoryTenantMfaStore();
    }

    @Bean
    @ConditionalOnMissingBean(TenantMfaService.class)
    @ConditionalOnProperty(name = "holon.tenant.identity.mfa.enabled",
            havingValue = "true", matchIfMissing = true)
    public TenantMfaService tenantMfaService(TenantMfaStore store,
                                             IdentityAuditPublisher auditPublisher,
                                             TenantIdentityProperties properties) {
        TenantIdentityProperties.Mfa mfa = properties.getMfa();
        return new DefaultTenantMfaService(store, Clock.systemUTC(), auditPublisher,
                mfa.getIssuer(), mfa.getDigits(), mfa.getPeriodSeconds(),
                mfa.getAllowedDriftSteps(), mfa.getBackupCodeCount());
    }

    @Bean
    @ConditionalOnMissingBean(MfaStepUpService.class)
    @ConditionalOnProperty(name = "holon.tenant.identity.mfa.enabled",
            havingValue = "true", matchIfMissing = true)
    public MfaStepUpService mfaStepUpService(TenantMfaService mfaService,
                                             TenantIdentityProperties properties) {
        return new DefaultMfaStepUpService(mfaService, Clock.systemUTC(),
                properties.getMfa().getStepUpValidity());
    }

    // -------------------------------------------------------------------------
    // Per-tenant identity providers (SSO extension point)
    // -------------------------------------------------------------------------

    @Bean
    @ConditionalOnMissingBean(TenantIdentityProviderRegistry.class)
    public TenantIdentityProviderRegistry tenantIdentityProviderRegistry(
            ObjectProvider<Datastore> datastoreProvider, TenantIdentityProperties properties) {
        IdentityStoreMode mode = properties.getIdentityProvider().getStore();
        if (mode == IdentityStoreMode.MEMORY) {
            return new InMemoryTenantIdentityProviderRegistry();
        }
        Datastore datastore = datastoreProvider.getIfAvailable();
        if (datastore != null) {
            return new DatastoreTenantIdentityProviderRegistry(
                    new TenantIdentityProviderDatastoreHelper(datastore));
        }
        if (mode == IdentityStoreMode.DATASTORE) {
            throw new IllegalStateException(
                    "holon.tenant.identity.identity-provider.store=DATASTORE requires a Holon Datastore bean");
        }
        log.warn("No Datastore bean available — identity-provider configuration uses an in-memory "
                + "registry and will not survive a restart.");
        return new InMemoryTenantIdentityProviderRegistry();
    }

    @Bean
    @ConditionalOnMissingBean(TenantIdentityProviderService.class)
    public TenantIdentityProviderService tenantIdentityProviderService(
            TenantIdentityProviderRegistry registry,
            ObjectProvider<TenantDetailsLoader> tenantDetailsLoaderProvider,
            IdentityAuditPublisher auditPublisher) {
        return new TenantIdentityProviderService(registry,
                tenantDetailsLoaderProvider.getIfAvailable(), auditPublisher, Clock.systemUTC());
    }

    // -------------------------------------------------------------------------
    // Optional tenant-audit bridge
    // -------------------------------------------------------------------------

    /**
     * Active only when the {@code tenant-audit} module is on the classpath and a
     * {@code TenantAuditService} bean exists. Keeping the audit types out of the outer class
     * means this module still loads without tenant-audit.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "com.holonplatform.multitenant.audit.TenantAuditService")
    static class TenantAuditBridgeConfiguration {

        @Bean
        @ConditionalOnBean(com.holonplatform.multitenant.audit.TenantAuditService.class)
        @ConditionalOnMissingBean(name = "tenantAuditIdentityAuditListener")
        public TenantAuditIdentityAuditListener tenantAuditIdentityAuditListener(
                com.holonplatform.multitenant.audit.TenantAuditService auditService,
                ObjectProvider<TenantDetailsLoader> tenantDetailsLoaderProvider) {
            return new TenantAuditIdentityAuditListener(auditService, tenantDetailsLoaderProvider);
        }
    }
}
