package com.holonplatform.multitenant.mail.config;

import com.holonplatform.mail.store.ProcessedMessageStore;
import com.holonplatform.multitenant.admin.service.TenantAdminService;
import com.holonplatform.multitenant.mail.TenantMailAccountResolver;
import com.holonplatform.multitenant.mail.TenantMailLock;
import com.holonplatform.multitenant.mail.TenantMailProcessorCustomizer;
import com.holonplatform.multitenant.mail.TenantMailProviderFactory;
import com.holonplatform.multitenant.mail.TenantMailSelector;
import com.holonplatform.multitenant.mail.TenantMailService;
import com.holonplatform.multitenant.mail.internal.ActiveTenantMailSelector;
import com.holonplatform.multitenant.mail.internal.DefaultTenantMailService;
import com.holonplatform.multitenant.mail.internal.JdbcTenantMailLock;
import com.holonplatform.multitenant.mail.internal.SharedTenantMailAccountResolver;
import com.holonplatform.multitenant.mail.internal.TenantMailPoller;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

import javax.sql.DataSource;
import java.util.List;

/**
 * Auto-configuration for multi-tenant mailbox automation.
 *
 * <p>Nothing is created unless {@code holon.tenant.mail.enabled=true} <em>and</em> the application
 * has supplied a {@link TenantMailProviderFactory}. The factory requirement is deliberate: without
 * it the module cannot talk to any mailbox, and starting a poller that resolves accounts it can
 * never open would only produce noise.
 *
 * <p>The single-tenant pipeline shipped with {@code holon-mail-core} backs off on its own here,
 * because it is conditional on a {@code MailProvider} bean and a multi-tenant application has
 * none — providers are built per tenant by the factory above.
 *
 * <p>Adding {@code holon-mail-gmail} changes that, and it is the usual thing to do, since the
 * per-tenant factory needs it. That module's auto-configuration is active by default and creates
 * its beans eagerly, so it either contributes a singleton {@code MailProvider} — which wakes the
 * single-tenant pipeline up and lets a context-free poller write activity records into the
 * platform schema — or, when {@code holon.mail.gmail.credentials-location} is unset, fails the
 * context at startup. Set {@code holon.mail.gmail.enabled=false}, which switches the whole module
 * off and leaves this one to build providers by hand. Turning off only
 * {@code holon.mail.scheduling-enabled} is not enough: it silences the poller but still builds the
 * stray provider, and does nothing about the startup failure.
 *
 * <p>An application typically supplies two beans: a {@link TenantMailProviderFactory} and one or
 * more {@link TenantMailProcessorCustomizer}s carrying the classifier, routes and handlers. When
 * each tenant has its own mailbox it also supplies a {@link TenantMailAccountResolver}, usually
 * backed by the tenant settings module.
 */
@AutoConfiguration
@EnableConfigurationProperties(TenantMailProperties.class)
@ConditionalOnProperty(prefix = "holon.tenant.mail", name = "enabled", havingValue = "true")
@ConditionalOnBean(TenantMailProviderFactory.class)
public class TenantMailAutoConfiguration {

    private static final Logger LOGGER = LoggerFactory.getLogger(TenantMailAutoConfiguration.class);

    /**
     * Falls back to the shared mailbox configuration when the application has not supplied a
     * resolver of its own.
     */
    @Bean
    @ConditionalOnMissingBean(TenantMailAccountResolver.class)
    public TenantMailAccountResolver sharedTenantMailAccountResolver(TenantMailProperties properties) {
        return new SharedTenantMailAccountResolver(properties.getShared());
    }

    /**
     * Selects every active tenant, optionally narrowed by a feature key.
     *
     * <p>Requires the tenant admin module. Applications without it must supply their own
     * {@link TenantMailSelector}.
     */
    @Bean
    @ConditionalOnMissingBean(TenantMailSelector.class)
    @ConditionalOnBean(TenantAdminService.class)
    public TenantMailSelector activeTenantMailSelector(TenantAdminService tenantAdminService,
                                                       TenantMailProperties properties) {
        return new ActiveTenantMailSelector(tenantAdminService, properties.getRequiredFeature());
    }

    /**
     * The cross-node mailbox lease, backed by a table in the platform schema.
     *
     * <p>Only created when explicitly enabled and a {@link DataSource} is present. When it is
     * absent the service falls back to {@link TenantMailLock#none()}, which is correct on a single
     * node and honestly unprotected on several.
     */
    @Bean
    @ConditionalOnMissingBean(TenantMailLock.class)
    @ConditionalOnClass(JdbcTemplate.class)
    @ConditionalOnBean(DataSource.class)
    @ConditionalOnProperty(prefix = "holon.tenant.mail.lock", name = "enabled", havingValue = "true")
    public TenantMailLock jdbcTenantMailLock(DataSource dataSource, TenantMailProperties properties) {
        final TenantMailProperties.Lock lock = properties.getLock();
        return new JdbcTenantMailLock(dataSource, lock.getTableName(), lock.getOwnerId());
    }

    /**
     * The per-tenant processor registry and runner.
     *
     * <p>The {@link ProcessedMessageStore} is resolved as a single optional bean rather than one
     * per tenant: a Holon Datastore in a SaaS deployment already routes through the tenant-aware
     * data source, so the same store instance writes into whichever schema is bound at the time.
     */
    @Bean
    @ConditionalOnMissingBean(TenantMailService.class)
    public TenantMailService tenantMailService(ObjectProvider<TenantMailSelector> selector,
                                               TenantMailAccountResolver accountResolver,
                                               TenantMailProviderFactory providerFactory,
                                               ObjectProvider<TenantMailProcessorCustomizer> customizers,
                                               ObjectProvider<ProcessedMessageStore> store,
                                               ObjectProvider<TenantMailLock> lock,
                                               TenantMailProperties properties) {
        final TenantMailSelector resolvedSelector = selector.getIfAvailable(TenantMailSelector::none);
        final List<TenantMailProcessorCustomizer> orderedCustomizers = customizers.orderedStream().toList();
        final TenantMailLock available = lock.getIfAvailable();
        if (properties.getLock().isEnabled() && available == null) {
            LOGGER.warn("Cross-node mailbox locking is enabled but no TenantMailLock could be created; "
                    + "mailboxes are NOT protected against concurrent polling by other nodes");
        }
        final TenantMailLock resolvedLock = available == null ? TenantMailLock.none() : available;
        return new DefaultTenantMailService(resolvedSelector, accountResolver, providerFactory,
                orderedCustomizers, store.getIfAvailable(), resolvedLock, properties);
    }

    /**
     * Enables the scheduled polling cycle.
     *
     * <p>Split into a nested configuration so that an application can keep the service for manual
     * or event-driven invocation while leaving the scheduler off, which is the right setup on nodes
     * that should only serve requests.
     */
    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    @ConditionalOnProperty(prefix = "holon.tenant.mail", name = "scheduling-enabled",
            havingValue = "true", matchIfMissing = true)
    public static class SchedulingConfiguration {

        @Bean
        @ConditionalOnMissingBean(TenantMailPoller.class)
        public TenantMailPoller tenantMailPoller(TenantMailService service) {
            return new TenantMailPoller(service);
        }
    }
}
