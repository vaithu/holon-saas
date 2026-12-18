package com.holonplatform.multitenant.admin;

import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.TenantDetailsRepository;
import com.holonplatform.multitenant.TenantDetailsRepositoryFactory;
import com.holonplatform.multitenant.admin.internal.DatabaseTenantAdminService;
import com.holonplatform.multitenant.admin.internal.SpringSecurityTenantAdminAuthorizer;
import com.holonplatform.multitenant.admin.internal.TenantDetailsDatastoreHelper;
import com.holonplatform.multitenant.admin.service.TenantAdminAuthorizer;
import com.holonplatform.multitenant.admin.service.TenantAdminService;
import com.holonplatform.multitenant.admin.service.TenantDataPurger;
import com.holonplatform.multitenant.lifecycle.TenantCacheInvalidationPublisher;
import com.holonplatform.multitenant.lifecycle.TenantSchemaCleanup;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.Optional;

/**
 * Spring Boot auto-configuration for the tenant-admin module.
 *
 * <p>Registers the {@link DatabaseTenantAdminService} as the default
 * {@link TenantAdminService} implementation when no other bean of that type
 * is present in the application context. It is backed by a plain Spring Data
 * {@link TenantDetailsRepository} via {@link TenantDetailsDatastoreHelper} and requires a
 * JPA {@code EntityManagerFactory} bean to be configured (e.g. via
 * {@code holon-starter-jpa-hibernate}).</p>
 *
 * <h2>Authorization</h2>
 * <p>Registers a default {@link TenantAdminAuthorizer} — {@link SpringSecurityTenantAdminAuthorizer}
 * — requiring the authority named by the property
 * <code>holon.tenant.admin.required-role</code> (default {@code PLATFORM_ADMIN}). The check fails
 * closed when no authenticated principal or no matching authority is present. Declare a custom
 * {@link TenantAdminAuthorizer} bean to replace it.</p>
 *
 * <h2>Deletion</h2>
 * <p>{@link TenantAdminService#delete(String)} runs every registered
 * {@link TenantDataPurger} and — when present — the {@link TenantSchemaCleanup} bean before the
 * tenant registry row is removed, and aborts (keeping the row) if a participant fails. When
 * neither participant is available the delete fails closed with a message pointing at
 * {@code TenantOffboardingService.terminate(...)}; the unsafe opt-out
 * <code>holon.tenant.admin.delete-requires-erasure-participant=false</code> restores the old
 * row-only delete and leaves tenant data behind.</p>
 *
 * <p>To use a custom persistence-backed implementation, declare a
 * {@code @Bean} of type {@link TenantAdminService} in your application
 * configuration — this auto-configuration will back off automatically.</p>
 *
 * <p><b>Note:</b> {@code @ComponentScan} must NOT be used inside an
 * {@code @AutoConfiguration} class (Spring Boot 4.x enforces this).
 * This module exposes only the {@link TenantAdminService} backend API; any
 * UI (Vaadin, React, REST clients, ...) built on top must be discovered by
 * the application's own component scan.</p>
 */
@AutoConfiguration
@org.springframework.boot.autoconfigure.AutoConfigureAfter(com.holonplatform.jpa.spring.boot.JpaAutoConfiguration.class)
public class TenantAdminAutoConfiguration {

    /**
     * Constructs the {@link TenantDetailsRepository} proxy via {@link TenantDetailsRepositoryFactory}
     * — see that factory's Javadoc for why a proper {@code JpaRepositoryFactoryBean}-based
     * construction (rather than a bare {@code JpaRepositoryFactory}) is required for the
     * resulting repository to actually be transactional.
     *
     * <p>{@link TenantDetailsRepository} lives in {@code tenant-core}, outside any consuming
     * application's own base package, so ordinary {@code @EnableJpaRepositories} component
     * scanning would never discover it.
     *
     * <p>Guarded with {@code @ConditionalOnBean(EntityManagerFactory.class)} (not just
     * {@code @ConditionalOnMissingBean(TenantDetailsRepository.class)}) so this bean method is
     * skipped entirely — rather than failing with an unsatisfied dependency — in test/override
     * scenarios that supply their own {@link TenantDetailsDatastoreHelper} bean without a real
     * JPA {@code EntityManagerFactory} on the context.
     */
    @Bean
    @ConditionalOnBean(EntityManagerFactory.class)
    @ConditionalOnMissingBean(TenantDetailsRepository.class)
    public TenantDetailsRepository tenantDetailsRepository(
            EntityManagerFactory entityManagerFactory, BeanFactory beanFactory) {
        return TenantDetailsRepositoryFactory.create(entityManagerFactory, beanFactory);
    }

    /**
     * Registers the {@link TenantDetailsDatastoreHelper} explicitly — it is not
     * {@code @Component}-scanned (it lives in an internal package outside any consuming
     * application's own base package), so this module must construct it itself.
     *
     * <p>The bean method is named distinctly ({@code adminTenantDetailsDatastoreHelper})
     * because {@code tenant-onboarding} declares its own, unrelated class with the identical
     * simple name {@code TenantDetailsDatastoreHelper} (each module owns its own helper
     * independently) — Spring bean names are a flat namespace regardless of type, so the
     * method names must not collide even though the types themselves are distinct.
     */
    @Bean
    @ConditionalOnMissingBean(TenantDetailsDatastoreHelper.class)
    public TenantDetailsDatastoreHelper adminTenantDetailsDatastoreHelper(
            TenantDetailsRepository repository, EntityManagerFactory entityManagerFactory) {
        EntityManager entityManager = SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory);
        return new TenantDetailsDatastoreHelper(repository, entityManager);
    }

    /**
     * Default fail-closed authorization for platform tenant administration.
     *
     * @param requiredRole authority name from {@code holon.tenant.admin.required-role}
     *                     (default {@code PLATFORM_ADMIN})
     */
    @Bean
    @ConditionalOnMissingBean(TenantAdminAuthorizer.class)
    public TenantAdminAuthorizer tenantAdminAuthorizer(
            @Value("${holon.tenant.admin.required-role:PLATFORM_ADMIN}") String requiredRole) {
        return new SpringSecurityTenantAdminAuthorizer(requiredRole);
    }

    @Bean
    @ConditionalOnMissingBean(TenantAdminService.class)
    public TenantAdminService tenantAdminService(TenantDetailsDatastoreHelper datastoreHelper,
            Optional<TenantDetailsLoader> tenantDetailsLoader,
            TenantAdminAuthorizer authorizer,
            ApplicationEventPublisher eventPublisher,
            ObjectProvider<TenantDataPurger> purgers,
            ObjectProvider<PlatformTransactionManager> transactionManager,
            ObjectProvider<TenantCacheInvalidationPublisher> invalidationPublisher,
            ObjectProvider<TenantSchemaCleanup> schemaCleanup,
            @Value("${holon.tenant.admin.delete-requires-erasure-participant:true}")
            boolean deleteRequiresErasureParticipant) {
        // The transaction manager is handed to the service so it can start each write's
        // transaction inside platform scope; without it the writes run unwrapped. The
        // invalidation publisher is optional here (a local Spring event publisher is registered
        // by the lifecycle auto-configuration, and the service falls back to local-only eviction
        // when none is present). Deleting fails closed unless a purge participant (a purger or a
        // schema cleanup) is registered — the property is the documented unsafe opt-out.
        return new DatabaseTenantAdminService(datastoreHelper, tenantDetailsLoader, authorizer,
                eventPublisher, purgers.orderedStream().toList(), transactionManager.getIfAvailable(),
                invalidationPublisher.getIfAvailable(), schemaCleanup.getIfAvailable(),
                deleteRequiresErasureParticipant);
    }
}
