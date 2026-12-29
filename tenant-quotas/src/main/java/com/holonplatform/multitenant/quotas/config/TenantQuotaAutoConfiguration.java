package com.holonplatform.multitenant.quotas.config;

import com.holonplatform.multitenant.HolonSaasRepositoryFactory;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsRepository;
import com.holonplatform.multitenant.TenantDetailsRepositoryFactory;
import com.holonplatform.multitenant.job.JobLock;
import com.holonplatform.multitenant.job.JobRunRecorder;
import com.holonplatform.multitenant.quotas.QuotaEnforcementPolicy;
import com.holonplatform.multitenant.quotas.QuotaMetricsRecorder;
import com.holonplatform.multitenant.quotas.QuotaUsageCounterStore;
import com.holonplatform.multitenant.quotas.QuotaUsageProvider;
import com.holonplatform.multitenant.quotas.TenantQuotaService;
import com.holonplatform.multitenant.quotas.internal.DefaultTenantQuotaService;
import com.holonplatform.multitenant.quotas.internal.JpaQuotaUsageCounterStore;
import com.holonplatform.multitenant.quotas.internal.MicrometerQuotaMetricsRecorder;
import com.holonplatform.multitenant.quotas.internal.QuotaAspect;
import com.holonplatform.multitenant.quotas.internal.QuotaReconciliationJob;
import com.holonplatform.multitenant.quotas.internal.QuotaReconciliationScheduler;
import com.holonplatform.multitenant.quotas.internal.QuotaUsageStoreHealthIndicator;
import com.holonplatform.multitenant.quotas.internal.TenantQuotaUsageRepository;
import com.holonplatform.multitenant.quotas.internal.UserCountQuotaProvider;
import com.holonplatform.multitenant.users.TenantUserService;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.util.List;
import java.util.function.Supplier;

/**
 * Spring Boot auto-configuration for the tenant quota subsystem.
 *
 * <h2>What is registered</h2>
 * <ul>
 *   <li>A {@link DefaultTenantQuotaService} wiring all discovered {@link QuotaUsageProvider} beans.</li>
 *   <li>A {@link UserCountQuotaProvider} for the built-in {@code max_users} quota.</li>
 *   <li>A {@link QuotaAspect} for {@code @EnforceQuota} (when AspectJ is present).</li>
 * </ul>
 *
 * <h2>Registering quota definitions</h2>
 * <pre>{@code
 * @Autowired TenantQuotaService quotaService;
 *
 * @PostConstruct
 * void setupQuotas() {
 *     quotaService.registerQuota(QuotaDefinition.builder(QuotaKeys.MAX_USERS)
 *         .limit(TenantPlan.FREE, 3).limit(TenantPlan.STARTER, 10)
 *         .limit(TenantPlan.PROFESSIONAL, 50).limit(TenantPlan.ENTERPRISE, -1)
 *         .build());
 *
 *     quotaService.registerQuota(QuotaDefinition.builder(QuotaKeys.MAX_CONTACTS)
 *         .limit(TenantPlan.FREE, 500).limit(TenantPlan.STARTER, 5_000)
 *         .limit(TenantPlan.PROFESSIONAL, 50_000).limit(TenantPlan.ENTERPRISE, -1)
 *         .build());
 * }
 * }</pre>
 *
 * <h2>Fail-closed enforcement</h2>
 * <p>A quota check that cannot be answered is a configuration error, not a licence to skip
 * enforcement. Each of the three ambiguous cases can be relaxed independently:
 * <table>
 *   <caption>Properties</caption>
 *   <tr><th>Property</th><th>Default</th><th>Meaning when {@code false}</th></tr>
 *   <tr><td>{@code holon.tenant.quotas.fail-on-unknown-definition}</td><td>{@code true}</td>
 *       <td>an unregistered quota key is treated as unlimited</td></tr>
 *   <tr><td>{@code holon.tenant.quotas.fail-on-missing-plan-limit}</td><td>{@code true}</td>
 *       <td>a plan with no configured limit is treated as unlimited</td></tr>
 *   <tr><td>{@code holon.tenant.quotas.fail-on-missing-tenant}</td><td>{@code true}</td>
 *       <td>a check with no tenant bound is treated as unlimited (and
 *       {@code @EnforceQuota} is bypassed)</td></tr>
 * </table>
 *
 * <h2>Shared, multi-instance-safe usage counters</h2>
 * <p>When a JPA {@code EntityManagerFactory} bean exists, a {@link JpaQuotaUsageCounterStore} is
 * registered over the {@code tenant_quota_usage} table (created by
 * {@code V1.6__operations.sql}) using a Spring Data JPA repository. Admissions then happen as a
 * single conditional {@code UPDATE} in the database, so two instances cannot both admit the last
 * unit — the per-JVM in-flight counter alone cannot prevent that. Without JPA the service keeps
 * the original single-instance behaviour. The counters are an admission ledger and can drift;
 * {@link QuotaReconciliationJob} resets them to the provider-derived counts.
 *
 * <table>
 *   <caption>Reconciliation properties</caption>
 *   <tr><th>Property</th><th>Default</th><th>Meaning</th></tr>
 *   <tr><td>{@code holon.tenant.quotas.reconciliation.enabled}</td><td>{@code false}</td>
 *       <td>Registers {@link QuotaReconciliationScheduler} (needs {@code @EnableScheduling} and a
 *       {@link JobLock} bean). Safe on every instance: the job takes the
 *       {@code quota.reconciliation} lock first.</td></tr>
 *   <tr><td>{@code holon.tenant.quotas.reconciliation.interval-ms}</td><td>{@code 900000}</td>
 *       <td>Fixed delay between reconciliation passes.</td></tr>
 *   <tr><td>{@code holon.tenant.quotas.metrics-enabled}</td><td>{@code true}</td>
 *       <td>Registers the Micrometer recorder when a {@code MeterRegistry} bean exists.</td></tr>
 * </table>
 *
 * <h2>Providing custom usage counts</h2>
 * <pre>{@code
 * @Component
 * public class ContactCountProvider implements QuotaUsageProvider {
 *     @Autowired ContactRepository repo;
 *     @Override public boolean supports(QuotaKey key) {
 *         return QuotaKeys.MAX_CONTACTS.key().equals(key.key());
 *     }
 *     @Override public long getCurrentUsage(String tenantId, QuotaKey key) {
 *         return repo.countByTenantId(tenantId);
 *     }
 * }
 * }</pre>
 */
@AutoConfiguration
// The shared counter store conditions on a DataSource and the metrics recorder on a MeterRegistry,
// and the reconciliation job on the JobLock. @ConditionalOnBean is evaluated in
// auto-configuration order, so without this the conditions would be tested before those beans
// exist and the beans would be silently absent. Referenced by name: the data/jdbc/metrics
// packages moved between Boot 3 and Boot 4 and unknown names are simply ignored.
@AutoConfigureAfter(name = {
        "com.holonplatform.multitenant.data.config.TenantDataAutoConfiguration",
        "com.holonplatform.multitenant.job.JobLockAutoConfiguration",
        "com.holonplatform.jpa.spring.boot.JpaAutoConfiguration",
        "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration",
        "org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration",
        "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
        "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.export.simple.SimpleMetricsExportAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.export.simple.SimpleMetricsExportAutoConfiguration"
})
public class TenantQuotaAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(UserCountQuotaProvider.class)
    public UserCountQuotaProvider userCountQuotaProvider(TenantUserService tenantUserService) {
        return new UserCountQuotaProvider(tenantUserService);
    }

    /**
     * The enforcement policy, built from the three {@code holon.tenant.quotas.*} properties.
     * All three default to {@code true} (fail closed) — see the class Javadoc.
     */
    @Bean
    @ConditionalOnMissingBean(QuotaEnforcementPolicy.class)
    public QuotaEnforcementPolicy quotaEnforcementPolicy(
            @Value("${holon.tenant.quotas.fail-on-unknown-definition:true}")
            boolean failOnUnknownDefinition,
            @Value("${holon.tenant.quotas.fail-on-missing-plan-limit:true}")
            boolean failOnMissingPlanLimit,
            @Value("${holon.tenant.quotas.fail-on-missing-tenant:true}")
            boolean failOnMissingTenant) {
        return new QuotaEnforcementPolicy(failOnUnknownDefinition, failOnMissingPlanLimit,
                failOnMissingTenant);
    }

    @Bean
    @ConditionalOnMissingBean(TenantQuotaService.class)
    public DefaultTenantQuotaService tenantQuotaService(
            @Autowired(required = false) List<QuotaUsageProvider> usageProviders,
            ObjectProvider<QuotaEnforcementPolicy> policy,
            ObjectProvider<QuotaUsageCounterStore> counterStore,
            ObjectProvider<QuotaMetricsRecorder> metricsRecorder) {
        return new DefaultTenantQuotaService(usageProviders, true,
                DefaultTenantQuotaService.DEFAULT_CACHE_TTL_MS,
                policy.getIfAvailable(QuotaEnforcementPolicy::strict),
                counterStore.getIfAvailable(),
                metricsRecorder.getIfAvailable(QuotaMetricsRecorder::noop));
    }

    /**
     * Shared admission ledger. Registered as soon as a JPA {@code EntityManagerFactory} bean
     * exists — the ledger is a single table in the database every instance already talks to, so
     * this is the default multi-instance-safe configuration rather than an opt-in. Applications
     * that want the old single-instance behaviour can declare their own
     * {@link QuotaUsageCounterStore} or {@link TenantQuotaService} bean.
     *
     * <p>The repository interface lives in an internal package outside any consuming
     * application's own base package, so it is built explicitly through
     * {@link HolonSaasRepositoryFactory} rather than discovered by repository scanning.
     */
    @Bean
    @ConditionalOnMissingBean(QuotaUsageCounterStore.class)
    @ConditionalOnBean(EntityManagerFactory.class)
    public JpaQuotaUsageCounterStore quotaUsageCounterStore(EntityManagerFactory entityManagerFactory,
                                                            BeanFactory beanFactory,
                                                            PlatformTransactionManager transactionManager) {
        TenantQuotaUsageRepository repository = HolonSaasRepositoryFactory.create(
                TenantQuotaUsageRepository.class, entityManagerFactory, beanFactory);
        // A shared entity manager, so the seed insert joins whichever transaction the template
        // opens rather than binding to one persistence context.
        return new JpaQuotaUsageCounterStore(repository,
                SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory),
                transactionManager);
    }

    /**
     * Drift repair for the shared counters. Needs the lock (cluster safety) and the store (there
     * is nothing to repair without it); the tenant list is read from the platform schema inside
     * {@link TenantContext#callInPlatformScope}, with the transaction opened there.
     */
    @Bean
    @ConditionalOnMissingBean(QuotaReconciliationJob.class)
    @ConditionalOnBean({JobLock.class, QuotaUsageCounterStore.class})
    public QuotaReconciliationJob quotaReconciliationJob(
            JobLock jobLock,
            TenantQuotaService tenantQuotaService,
            @Autowired(required = false) List<QuotaUsageProvider> usageProviders,
            QuotaUsageCounterStore counterStore,
            ObjectProvider<TenantDetailsRepository> tenantDetailsRepository,
            ObjectProvider<EntityManagerFactory> entityManagerFactory,
            BeanFactory beanFactory,
            ObjectProvider<JobRunRecorder> jobRunRecorder) {
        return new QuotaReconciliationJob(jobLock, tenantQuotaService, usageProviders, counterStore,
                tenantsSupplier(tenantDetailsRepository, entityManagerFactory, beanFactory),
                QuotaReconciliationJob.DEFAULT_LEASE, Clock.systemUTC(),
                jobRunRecorder.getIfAvailable(JobRunRecorder::noop));
    }

    /**
     * Opt-in schedule for {@link QuotaReconciliationJob}
     * ({@code holon.tenant.quotas.reconciliation.enabled=true}). Safe on every instance: the job
     * itself holds the cluster-wide lock.
     */
    @Bean
    @ConditionalOnMissingBean(QuotaReconciliationScheduler.class)
    @ConditionalOnBean(QuotaReconciliationJob.class)
    @ConditionalOnProperty(prefix = "holon.tenant.quotas.reconciliation", name = "enabled",
            havingValue = "true")
    public QuotaReconciliationScheduler quotaReconciliationScheduler(QuotaReconciliationJob job) {
        return new QuotaReconciliationScheduler(job);
    }

    private static Supplier<List<TenantDetails>> tenantsSupplier(
            ObjectProvider<TenantDetailsRepository> tenantDetailsRepository,
            ObjectProvider<EntityManagerFactory> entityManagerFactory,
            BeanFactory beanFactory) {
        return () -> TenantContext.callInPlatformScope(() -> {
            TenantDetailsRepository repository = tenantDetailsRepository.getIfAvailable();
            if (repository == null) {
                EntityManagerFactory emf = entityManagerFactory.getIfAvailable();
                if (emf == null) {
                    throw new IllegalStateException("Quota reconciliation cannot enumerate tenants: "
                            + "no TenantDetailsRepository and no EntityManagerFactory bean is available");
                }
                repository = TenantDetailsRepositoryFactory.create(emf, beanFactory);
            }
            return repository.findAll();
        });
    }

    @Bean
    @ConditionalOnMissingBean(QuotaAspect.class)
    @ConditionalOnClass(name = "org.aspectj.lang.annotation.Aspect")
    public QuotaAspect quotaAspect(TenantQuotaService tenantQuotaService,
                                   ObjectProvider<QuotaEnforcementPolicy> policy) {
        return new QuotaAspect(tenantQuotaService,
                policy.getIfAvailable(QuotaEnforcementPolicy::strict));
    }

    // ── Metrics (optional) ────────────────────────────────────────────────────

    /**
     * Nested so Micrometer is never resolved when it is not on the classpath.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(MeterRegistry.class)
    static class QuotaMetricsConfiguration {

        @Bean
        @ConditionalOnBean(MeterRegistry.class)
        @ConditionalOnMissingBean(QuotaMetricsRecorder.class)
        @ConditionalOnProperty(prefix = "holon.tenant.quotas", name = "metrics-enabled",
                havingValue = "true", matchIfMissing = true)
        public QuotaMetricsRecorder micrometerQuotaMetricsRecorder(MeterRegistry meterRegistry) {
            return new MicrometerQuotaMetricsRecorder(meterRegistry);
        }
    }

    // ── Health (optional) ─────────────────────────────────────────────────────

    /**
     * Nested so Spring Boot's health API is never resolved when the health module is not on the
     * classpath. The indicator reports whether the shared quota ledger is reachable; it never
     * throws.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.health.contributor.HealthIndicator")
    static class QuotaHealthConfiguration {

        @Bean
        @ConditionalOnBean(QuotaUsageCounterStore.class)
        @ConditionalOnMissingBean(QuotaUsageStoreHealthIndicator.class)
        public QuotaUsageStoreHealthIndicator quotaUsageStoreHealthIndicator(
                QuotaUsageCounterStore counterStore) {
            return new QuotaUsageStoreHealthIndicator(counterStore);
        }
    }
}

