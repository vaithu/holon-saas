package com.holonplatform.multitenant.admin.lifecycle;

import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.admin.internal.DefaultTenantOffboardingService;
import com.holonplatform.multitenant.admin.internal.TenantCacheInvalidationListener;
import com.holonplatform.multitenant.admin.internal.TenantDetailsDatastoreHelper;
import com.holonplatform.multitenant.admin.internal.TenantLifecycleStore;
import com.holonplatform.multitenant.admin.internal.TenantTableDataPurger;
import com.holonplatform.multitenant.admin.lifecycle.export.CsvTenantDataExporter;
import com.holonplatform.multitenant.admin.lifecycle.export.JsonlTenantDataExporter;
import com.holonplatform.multitenant.admin.lifecycle.export.TenantDataExportSource;
import com.holonplatform.multitenant.admin.lifecycle.export.TenantDataExporter;
import com.holonplatform.multitenant.admin.service.TenantAdminAuthorizer;
import com.holonplatform.multitenant.admin.service.TenantDataPurger;
import com.holonplatform.multitenant.job.JobLock;
import com.holonplatform.multitenant.job.JobRunRecorder;
import com.holonplatform.multitenant.job.NoOpJobLock;
import com.holonplatform.multitenant.lifecycle.ApplicationEventTenantCacheInvalidationPublisher;
import com.holonplatform.multitenant.lifecycle.TenantCacheInvalidationPublisher;
import com.holonplatform.multitenant.lifecycle.TenantSchemaCleanup;
import com.holonplatform.multitenant.lifecycle.TenantTableDataAccess;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.util.List;
import java.util.Optional;

/**
 * Spring Boot auto-configuration for tenant offboarding and lifecycle reconciliation.
 *
 * <h2>What is registered</h2>
 * <ul>
 *   <li>{@link TenantLifecycleStore} — attribute-backed lifecycle record on the platform tenant
 *       entity (the framework ships no platform-schema migration, so the existing
 *       {@code tenant_attributes} table is used).</li>
 *   <li>{@link TenantOffboardingService} / {@link TenantOffboardingReconciler} — default
 *       {@link DefaultTenantOffboardingService} (override by declaring your own
 *       {@code TenantOffboardingService} bean; a custom bean must also implement
 *       {@code TenantOffboardingReconciler} or startup fails closed, because otherwise pending
 *       terminations would never be purged).</li>
 *   <li>{@link TenantOffboardingReaper} — scheduled reconciler that acquires a {@link JobLock}
 *       before running ({@code holon.tenant.lifecycle.reaper.enabled=false} disables it).</li>
 *   <li>Built-in {@link TenantDataExporter}s ({@link JsonlTenantDataExporter},
 *       {@link CsvTenantDataExporter}) unless the application declares its own
 *       {@link TenantDataExporter} bean.</li>
 *   <li>{@link TenantCacheInvalidationPublisher} — default local Spring-event publisher unless
 *       the application (or a distributed cache module) provides one.</li>
 *   <li>{@link TenantCacheInvalidationListener} — evicts local cached tenant details whenever a
 *       {@link com.holonplatform.multitenant.event.TenantStatusChangedEvent} or
 *       {@link com.holonplatform.multitenant.lifecycle.TenantCacheInvalidationEvent} arrives.</li>
 *   <li>{@link JobLock} — falls back to {@link NoOpJobLock} when no distributed lock is
 *       registered (single-instance only; a warning is logged at startup).</li>
 * </ul>
 */
@AutoConfiguration
// Ordering hints are given by name: tenant-admin has no compile dependency on tenant-onboarding,
// and the onboarding/job-lock auto-configurations are optional at runtime. Running after
// JobLockAutoConfiguration matters: its JobLock honours holon.tenant.job-lock.type, so it must
// register before this class's single-instance fallback would otherwise win the
// @ConditionalOnMissingBean race.
@org.springframework.boot.autoconfigure.AutoConfigureAfter(name = {
		"com.holonplatform.multitenant.admin.TenantAdminAutoConfiguration",
		"com.holonplatform.multitenant.onboarding.config.TenantOnboardingAutoConfiguration",
		"com.holonplatform.multitenant.job.JobLockAutoConfiguration",
		// So @ConditionalOnBean(TenantTableDataAccess.class) sees the row-level data access bean
		"com.holonplatform.multitenant.data.config.TenantDataAutoConfiguration" })
@EnableConfigurationProperties(TenantLifecycleProperties.class)
@EnableScheduling
public class TenantLifecycleAutoConfiguration {

	private static final Logger log = LoggerFactory.getLogger(TenantLifecycleAutoConfiguration.class);

	/**
	 * Single-JVM fallback lock. Multi-instance deployments must register a distributed
	 * {@link JobLock}; the reaper logs a warning at startup when this fallback is used.
	 */
	@Bean
	@ConditionalOnMissingBean(JobLock.class)
	public JobLock tenantLifecycleJobLock() {
		return new NoOpJobLock();
	}

	/**
	 * Default cache invalidation publisher. It only reaches the local instance; a multi-instance
	 * deployment must replace it with a distributed implementation or accept the
	 * {@code holon.tenant.details-cache-ttl-ms} staleness window on other instances.
	 */
	@Bean
	@ConditionalOnMissingBean(TenantCacheInvalidationPublisher.class)
	public TenantCacheInvalidationPublisher tenantCacheInvalidationPublisher(
			ApplicationEventPublisher eventPublisher) {
		log.warn("Using the local-only tenant cache invalidation publisher. Other instances will "
				+ "keep serving cached tenant details until the cache TTL elapses; register a "
				+ "distributed TenantCacheInvalidationPublisher for a multi-instance deployment.");
		return new ApplicationEventTenantCacheInvalidationPublisher(eventPublisher);
	}

	@Bean
	@ConditionalOnMissingBean(TenantCacheInvalidationListener.class)
	public TenantCacheInvalidationListener tenantCacheInvalidationListener(
			ObjectProvider<TenantDetailsLoader> tenantDetailsLoader) {
		return new TenantCacheInvalidationListener(tenantDetailsLoader);
	}

	@Bean
	@ConditionalOnMissingBean(TenantLifecycleStore.class)
	public TenantLifecycleStore tenantLifecycleStore(TenantDetailsDatastoreHelper datastoreHelper) {
		return new TenantLifecycleStore(datastoreHelper);
	}

	/**
	 * Built-in JSONL/CSV exporters. Registered only when the application declares no
	 * {@link TenantDataExporter} bean of its own, so a custom exporter set replaces both.
	 */
	@Configuration(proxyBeanMethods = false)
	@ConditionalOnMissingBean(TenantDataExporter.class)
	static class BuiltInExportersConfiguration {

		@Bean
		public JsonlTenantDataExporter jsonlTenantDataExporter(
				ObjectProvider<TenantDataExportSource> sources,
				ObjectProvider<TenantTableDataAccess> tenantTableDataAccess) {
			return new JsonlTenantDataExporter(sources.orderedStream().toList(),
					tenantTableDataAccess.getIfAvailable());
		}

		@Bean
		public CsvTenantDataExporter csvTenantDataExporter(
				ObjectProvider<TenantDataExportSource> sources,
				ObjectProvider<TenantTableDataAccess> tenantTableDataAccess) {
			return new CsvTenantDataExporter(sources.orderedStream().toList(),
					tenantTableDataAccess.getIfAvailable());
		}
	}

	/**
	 * Row-level erasure participant backed by the framework's {@link TenantTableDataAccess}.
	 *
	 * <p>Registered only when a {@code TenantTableDataAccess} bean exists: in a deployment
	 * without one there is no row-level erasure path, and registering a bridge that erases
	 * nothing would satisfy the fail-closed participant check while leaving rows behind. The
	 * bridge still asks the data access whether it can erase this tenant
	 * ({@link com.holonplatform.multitenant.admin.service.TenantDataPurger#canPurge(String)}), so
	 * an access that cannot isolate every existing table is skipped as a non-participant.
	 */
	@Bean
	@ConditionalOnBean(TenantTableDataAccess.class)
	@ConditionalOnMissingBean(TenantTableDataPurger.class)
	public TenantTableDataPurger tenantTableDataPurger(TenantTableDataAccess tenantTableDataAccess) {
		return new TenantTableDataPurger(tenantTableDataAccess);
	}

	@Bean
	@ConditionalOnMissingBean(TenantOffboardingService.class)
	public TenantOffboardingService tenantOffboardingService(
			TenantLifecycleStore store,
			TenantAdminAuthorizer authorizer,
			ApplicationEventPublisher eventPublisher,
			ObjectProvider<TenantDataExporter> exporters,
			ObjectProvider<TenantDataPurger> purgers,
			ObjectProvider<TenantDataAnonymizer> anonymizers,
			ObjectProvider<TenantCacheInvalidationPublisher> invalidationPublisher,
			ObjectProvider<TenantSchemaCleanup> schemaCleanup,
			ObjectProvider<TenantDetailsLoader> tenantDetailsLoader,
			ObjectProvider<PlatformTransactionManager> transactionManager,
			TenantLifecycleProperties properties) {
		return new DefaultTenantOffboardingService(
				store,
				authorizer,
				eventPublisher,
				exporters.orderedStream().toList(),
				purgers.orderedStream().toList(),
				anonymizers.orderedStream().toList(),
				invalidationPublisher.getIfAvailable(),
				schemaCleanup.getIfAvailable(),
				Optional.ofNullable(tenantDetailsLoader.getIfAvailable()),
				transactionManager.getIfAvailable(),
				properties,
				Clock.systemUTC());
	}

	/**
	 * The reaper is wired to the {@link TenantOffboardingReconciler} bean, which in the default
	 * setup is the {@link TenantOffboardingService} itself — there is deliberately no second bean
	 * aliasing the same instance, because two bean definitions of one object make every
	 * {@code hasSingleBean(...)} assertion and every by-type injection ambiguous. A custom
	 * {@link TenantOffboardingService} must therefore implement
	 * {@link TenantOffboardingReconciler} (or the application must register its own reconciler
	 * bean); otherwise this bean cannot be created and startup fails, which is the intended
	 * outcome — an interrupted termination that nothing can resume would silently never be purged.
	 */
	@Bean
	@ConditionalOnMissingBean(TenantOffboardingReaper.class)
	@ConditionalOnProperty(prefix = "holon.tenant.lifecycle.reaper", name = "enabled",
			havingValue = "true", matchIfMissing = true)
	public TenantOffboardingReaper tenantOffboardingReaper(
			TenantOffboardingReconciler reconciler,
			JobLock jobLock,
			TenantLifecycleProperties properties,
			ObjectProvider<JobRunRecorder> jobRunRecorder) {
		if (!jobLock.isDistributed()) {
			log.warn("Scheduled tenant offboarding reconciliation is using the single-instance {} "
					+ "JobLock. In a multi-instance deployment register a distributed JobLock or "
					+ "disable the reaper with holon.tenant.lifecycle.reaper.enabled=false.",
					jobLock.getClass().getSimpleName());
		}
		return new TenantOffboardingReaper(reconciler, jobLock, properties.getReaper().getLease(),
				jobRunRecorder.getIfAvailable(JobRunRecorder::noop));
	}
}
