package com.holonplatform.multitenant.audit.config;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.TenantDetailsRepository;
import com.holonplatform.multitenant.TenantDetailsRepositoryFactory;
import com.holonplatform.multitenant.HolonSaasRepositoryFactory;
import com.holonplatform.multitenant.audit.ActorResolver;
import com.holonplatform.multitenant.audit.AuditErasureService;
import com.holonplatform.multitenant.audit.AuditExportService;
import com.holonplatform.multitenant.audit.AuditIntegrityService;
import com.holonplatform.multitenant.audit.AuditMetricsRecorder;
import com.holonplatform.multitenant.audit.AuditRetentionService;
import com.holonplatform.multitenant.audit.CriticalAuditNotifier;
import com.holonplatform.multitenant.audit.IpAddressResolver;
import com.holonplatform.multitenant.audit.SecurityContextActorResolver;
import com.holonplatform.multitenant.audit.TenantAuditService;
import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.multitenant.audit.internal.*;
import com.holonplatform.multitenant.job.JobLock;
import com.holonplatform.multitenant.job.JobRunRecorder;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;

/**
 * Spring Boot auto-configuration for the tenant audit subsystem.
 *
 * <p>Registers the following beans when none of the same type is already present:
 * <ul>
 *   <li>{@link TenantAuditService} — {@link DatabaseTenantAuditService}, backed by Holon
 *       Datastore via {@link AuditEntryDatastoreHelper}. A {@code Datastore} bean must be
 *       configured (e.g. via {@code holon-datastore-jpa}) for this module to start.</li>
 *   <li>{@link ActorResolver} — {@link SecurityContextActorResolver} (named
 *       {@code securityContextActorResolver}), reading the current username from Spring
 *       Security's {@code SecurityContextHolder} (falling back to {@link ActorResolver#SYSTEM}
 *       when nothing is authenticated). This same bean also satisfies Spring Data JPA's
 *       {@code AuditorAware<String>} — see {@link SecurityContextActorResolver}'s Javadoc for
 *       how to wire {@code @EnableJpaAuditing} to it without writing your own
 *       {@code AuditorAware}. {@link SystemActorResolver} (always {@code "system"}, no Spring
 *       Security lookup at all) remains available for explicit use if preferred.</li>
 *   <li>{@link AuditAspect} — conditionally, only when AspectJ is on the classpath</li>
 *   <li>{@link IpAddressResolver} —
 *       {@link HttpRequestIpAddressResolver}, which records the current servlet request's
 *       remote address when Spring Web is on the classpath and nothing otherwise</li>
 *   <li>{@link CriticalAuditNotifier} — {@link LoggingCriticalAuditNotifier} by default;
 *       replace it with a pager/SIEM integration to be told about CRITICAL entries</li>
 *   <li>{@link AuditMetricsRecorder} — registered only when Micrometer and a
 *       {@code MeterRegistry} bean are present ({@link MicrometerAuditMetricsRecorder});
 *       otherwise the audit service falls back to the no-op recorder</li>
 *   <li>{@link AuditIntegrityService}, {@link AuditExportService}, {@link AuditErasureService},
 *       {@link AuditRetentionService} — the audit hardening services</li>
 *   <li>{@link AuditChainHeadStore} — {@link JpaAuditChainHeadStore} when JPA locking
 *       infrastructure is present (an {@code EntityManagerFactory} plus a
 *       {@code PlatformTransactionManager}), otherwise {@link LatestEntryHashAuditChainHeadStore}.
 *       The chain head row is locked with a pessimistic write lock to serialise audit writes per
 *       tenant and keep the hash chain linear across instances.</li>
 *   <li>{@link AuditRetentionJob} — only when a {@link JobLock} bean exists (the default
 *       {@code JobLockAutoConfiguration} always contributes one), because purging must be
 *       cluster-safe. Its schedule is opt-in: see {@link #auditRetentionScheduler}.</li>
 * </ul>
 *
 * <h2>Properties</h2>
 * <table>
 *   <caption>Audit retention properties</caption>
 *   <tr><th>Property</th><th>Default</th><th>Meaning</th></tr>
 *   <tr><td>{@code holon.tenant.audit.retention.enabled}</td><td>{@code false}</td>
 *       <td>Registers {@link AuditRetentionScheduler}. The application also needs
 *       {@code @EnableScheduling}. Safe to enable on every instance: the job takes the
 *       {@code audit.retention} {@link JobLock} before touching a single row.</td></tr>
 *   <tr><td>{@code holon.tenant.audit.retention.interval-ms}</td><td>{@code 3600000}</td>
 *       <td>Fixed delay between retention passes.</td></tr>
 *   <tr><td>{@code holon.tenant.audit.retention.period}</td><td>{@code P90D}</td>
 *       <td>How long entries are kept. Accepts an ISO-8601 duration ({@code P90D}) or a simple
 *       one ({@code 90d}). Shorter values are not a compliance decision the framework can make
 *       for you — set it explicitly.</td></tr>
 * </table>
 */
@AutoConfiguration
// Two conditions below depend on beans contributed by other auto-configurations — a
// MeterRegistry (metrics section) and the JobLock (retention job). @ConditionalOnBean is
// evaluated in auto-configuration order, so without this ordering both conditions would be
// tested before those beans exist and the beans would be silently absent. Referenced by name;
// the metrics package moved between Boot 3 and Boot 4 and unknown names are ignored.
@AutoConfigureAfter(name = {
        "com.holonplatform.multitenant.job.JobLockAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.export.simple.SimpleMetricsExportAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.export.simple.SimpleMetricsExportAutoConfiguration"
})
@Import(TenantAuditEntityScanRegistrar.class)
public class TenantAuditAutoConfiguration {

    /**
     * Registers the {@link AuditEntryDatastoreHelper} explicitly — it is not
     * {@code @Component}-scanned (it lives in an internal package outside any consuming
     * application's own base package), so this module must construct it itself.
     */
    @Bean
    @ConditionalOnMissingBean(AuditEntryDatastoreHelper.class)
    public AuditEntryDatastoreHelper auditEntryDatastoreHelper(Datastore datastore) {
        return new AuditEntryDatastoreHelper(datastore);
    }

    /**
     * Per-tenant audit chain head coordination.
     *
     * <p>The locking implementation needs a JPA {@code EntityManagerFactory} (for the Spring Data
     * JPA repository proxy, built programmatically through {@link HolonSaasRepositoryFactory} so
     * no repository scan is required) and a {@code PlatformTransactionManager} (to seed a missing
     * head row in its own transaction without poisoning the caller's). When either is absent —
     * contexts exercising the audit service without JPA — the fallback derives the previous hash
     * from the newest hashed entry on each write, i.e. the previous behaviour.
     */
    @Bean
    @ConditionalOnMissingBean(AuditChainHeadStore.class)
    public AuditChainHeadStore auditChainHeadStore(
            AuditEntryDatastoreHelper datastoreHelper,
            ObjectProvider<EntityManagerFactory> entityManagerFactory,
            ObjectProvider<PlatformTransactionManager> transactionManager,
            BeanFactory beanFactory) {
        EntityManagerFactory emf = entityManagerFactory.getIfAvailable();
        PlatformTransactionManager txManager = transactionManager.getIfAvailable();
        if (emf == null || txManager == null) {
            return new LatestEntryHashAuditChainHeadStore(datastoreHelper);
        }
        TenantAuditChainHeadRepository repository = HolonSaasRepositoryFactory.create(
                TenantAuditChainHeadRepository.class, emf, beanFactory);
        return new JpaAuditChainHeadStore(repository, datastoreHelper, txManager);
    }

    @Bean
    @ConditionalOnMissingBean(TenantAuditService.class)
    public TenantAuditService databaseTenantAuditService(AuditEntryDatastoreHelper datastoreHelper,
                                                        ObjectProvider<CriticalAuditNotifier> notifier,
                                                        ObjectProvider<AuditMetricsRecorder> metricsRecorder,
                                                        ObjectProvider<AuditChainHeadStore> chainHeadStore) {
        return new DatabaseTenantAuditService(datastoreHelper,
                notifier.getIfAvailable(LoggingCriticalAuditNotifier::new),
                metricsRecorder.getIfAvailable(AuditMetricsRecorder::noop),
                chainHeadStore.getIfAvailable(
                        () -> new LatestEntryHashAuditChainHeadStore(datastoreHelper)));
    }

    /**
     * Default alerting: every CRITICAL entry is written to the application log at ERROR level,
     * which is what existing log-based alerting already picks up. Replace this bean to page,
     * mail or forward to a SIEM.
     *
     * <p>The default is deliberately a local one: an unreachable alert channel must not be able
     * to roll back the audit write it is alerting about, so
     * {@link DatabaseTenantAuditService} invokes the notifier after the writing transaction
     * commits (immediately when none is active) and swallows any exception it throws (logging
     * it).
     */
    @Bean
    @ConditionalOnMissingBean(CriticalAuditNotifier.class)
    public CriticalAuditNotifier criticalAuditNotifier() {
        return new LoggingCriticalAuditNotifier();
    }

    /**
     * See the class Javadoc — named explicitly ({@code securityContextActorResolver}) so
     * applications can reference it from {@code @EnableJpaAuditing(auditorAwareRef = "...")}
     * without needing to declare their own {@code AuditorAware<String>} bean.
     */
    @Bean(name = "securityContextActorResolver")
    @ConditionalOnMissingBean(ActorResolver.class)
    public SecurityContextActorResolver securityContextActorResolver() {
        return new SecurityContextActorResolver();
    }

    /**
     * Registers the default client-IP resolver. No classpath conditional is needed: the
     * implementation looks Spring Web up reflectively and degrades to "no IP address" when it
     * is absent, so applications without a web layer still start.
     */
    @Bean
    @ConditionalOnMissingBean(IpAddressResolver.class)
    public IpAddressResolver ipAddressResolver() {
        return new HttpRequestIpAddressResolver();
    }

    @Bean
    @ConditionalOnMissingBean(AuditAspect.class)
    @ConditionalOnClass(name = "org.aspectj.lang.annotation.Aspect")
    public AuditAspect auditAspect(TenantAuditService auditService, ActorResolver actorResolver,
                                   ObjectProvider<IpAddressResolver> ipAddressResolver) {
        return new AuditAspect(auditService, actorResolver, ipAddressResolver.getIfAvailable());
    }

    // ── Audit hardening services ──────────────────────────────────────────────

    @Bean
    @ConditionalOnMissingBean(AuditIntegrityService.class)
    public AuditIntegrityService auditIntegrityService(AuditEntryDatastoreHelper datastoreHelper) {
        return new DatabaseAuditIntegrityService(datastoreHelper);
    }

    @Bean
    @ConditionalOnMissingBean(AuditExportService.class)
    public AuditExportService auditExportService(TenantAuditService auditService) {
        return new DefaultAuditExportService(auditService);
    }

    @Bean
    @ConditionalOnMissingBean(AuditErasureService.class)
    public AuditErasureService auditErasureService(AuditEntryDatastoreHelper datastoreHelper,
                                                   TenantAuditService auditService,
                                                   ObjectProvider<AuditChainHeadStore> chainHeadStore) {
        return new DefaultAuditErasureService(datastoreHelper, auditService,
                chainHeadStore.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean(AuditRetentionService.class)
    public AuditRetentionService auditRetentionService(AuditEntryDatastoreHelper datastoreHelper) {
        return new DefaultAuditRetentionService(datastoreHelper);
    }

    /**
     * The cluster-safe retention job. Registered only when a {@link JobLock} bean exists, so a
     * context that does not pull in {@code JobLockAutoConfiguration} (a slice test, a
     * non-scheduled deployment) still starts — the job is the only audit bean that needs the
     * lock. Without the lock there is no job rather than an unlocked job: purging from every
     * instance at once is exactly what the lock exists to prevent.
     *
     * <p>The tenant list is read from the platform schema inside
     * {@link TenantContext#callInPlatformScope} — the Spring Data repository call opens its
     * transaction there, so the connection is checked out in platform scope. A
     * {@link TenantDetailsRepository} bean is used when present (it is in any application that
     * runs {@code tenant-onboarding}); otherwise one is built from the
     * {@code EntityManagerFactory}, which is how every other framework module obtains it.
     */
    @Bean
    @ConditionalOnMissingBean(AuditRetentionJob.class)
    @ConditionalOnBean(JobLock.class)
    public AuditRetentionJob auditRetentionJob(
            JobLock jobLock,
            AuditRetentionService auditRetentionService,
            ObjectProvider<TenantDetailsRepository> tenantDetailsRepository,
            ObjectProvider<EntityManagerFactory> entityManagerFactory,
            BeanFactory beanFactory,
            ObjectProvider<JobRunRecorder> jobRunRecorder,
            @Value("${holon.tenant.audit.retention.period:P90D}") String retentionPeriod) {
        return new AuditRetentionJob(jobLock, auditRetentionService,
                tenantsSupplier(tenantDetailsRepository, entityManagerFactory, beanFactory),
                parseRetentionPeriod(retentionPeriod), AuditRetentionJob.DEFAULT_LEASE, Clock.systemUTC(),
                jobRunRecorder.getIfAvailable(JobRunRecorder::noop));
    }

    /**
     * Parses {@code holon.tenant.audit.retention.period} explicitly rather than letting
     * {@code @Value} convert it to a {@link Duration}.
     *
     * <p>Two reasons: a plain {@code ApplicationContext} (slice tests, {@code ApplicationContextRunner})
     * has no String→Duration converter, so binding the property straight to a Duration made the
     * context fail to start outside a full Boot application; and the documented property also
     * accepts the simple style ({@code 90d}, {@code 12h}, {@code 30m}), which ISO-8601 parsing
     * rejects. An unparseable value fails the context instead of silently retaining nothing.
     */
    static Duration parseRetentionPeriod(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("holon.tenant.audit.retention.period must not be blank");
        }
        String trimmed = value.trim();
        try {
            return Duration.parse(trimmed);
        } catch (java.time.format.DateTimeParseException ignored) {
            // not ISO-8601 — try the simple style below
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("^(\\d+)\\s*(ms|s|m|h|d)$")
                .matcher(trimmed.toLowerCase(java.util.Locale.ROOT));
        if (!matcher.matches()) {
            throw new IllegalArgumentException("holon.tenant.audit.retention.period must be an "
                    + "ISO-8601 duration (P90D) or a simple one (90d, 12h, 30m, 45s, 500ms), but was: "
                    + value);
        }
        long amount = Long.parseLong(matcher.group(1));
        return switch (matcher.group(2)) {
            case "ms" -> Duration.ofMillis(amount);
            case "s" -> Duration.ofSeconds(amount);
            case "m" -> Duration.ofMinutes(amount);
            case "h" -> Duration.ofHours(amount);
            default -> Duration.ofDays(amount);
        };
    }

    /**
     * Opt-in schedule for {@link AuditRetentionJob}. Off by default: scheduling is deployment
     * policy, and the application has to enable it explicitly
     * ({@code holon.tenant.audit.retention.enabled=true} plus {@code @EnableScheduling}). It is
     * safe to enable on every instance because the job itself takes the cluster-wide lock.
     */
    @Bean
    @ConditionalOnMissingBean(AuditRetentionScheduler.class)
    @ConditionalOnBean(JobLock.class)
    @ConditionalOnProperty(prefix = "holon.tenant.audit.retention", name = "enabled",
            havingValue = "true")
    public AuditRetentionScheduler auditRetentionScheduler(AuditRetentionJob auditRetentionJob) {
        return new AuditRetentionScheduler(auditRetentionJob);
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
                    throw new IllegalStateException("Audit retention cannot enumerate tenants: no "
                            + "TenantDetailsRepository and no EntityManagerFactory bean is available");
                }
                repository = TenantDetailsRepositoryFactory.create(emf, beanFactory);
            }
            return repository.findAll();
        });
    }

    /**
     * Closes the audit loop for access-control changes: {@code tenant-permissions} publishes
     * {@code TenantAccessChangeEvent} for every role, permission and user-membership mutation
     * (it cannot call {@link TenantAuditService} itself without a reactor cycle), and this
     * listener records them. Without it, permission grants and role deletions leave no audit
     * trail at all.
     */
    @Bean
    @ConditionalOnMissingBean(TenantAccessChangeAuditListener.class)
    public TenantAccessChangeAuditListener tenantAccessChangeAuditListener(
            TenantAuditService auditService,
            ObjectProvider<TenantDetailsLoader> tenantDetailsLoader) {
        return new TenantAccessChangeAuditListener(auditService, tenantDetailsLoader);
    }

    // ── Metrics (optional) ────────────────────────────────────────────────────

    /**
     * Isolated in its own nested {@code @Configuration} class gated by {@code @ConditionalOnClass}
     * at the class level, so that {@code io.micrometer.core.instrument.MeterRegistry} is never
     * resolved when Micrometer is not on the application's classpath — the outer configuration
     * (and therefore the whole audit subsystem) still loads without it.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(MeterRegistry.class)
    static class AuditMetricsConfiguration {

        @Bean
        @ConditionalOnBean(MeterRegistry.class)
        @ConditionalOnMissingBean(AuditMetricsRecorder.class)
        public AuditMetricsRecorder micrometerAuditMetricsRecorder(MeterRegistry meterRegistry) {
            return new MicrometerAuditMetricsRecorder(meterRegistry);
        }
    }
}
