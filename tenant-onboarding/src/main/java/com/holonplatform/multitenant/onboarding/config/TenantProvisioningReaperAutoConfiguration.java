package com.holonplatform.multitenant.onboarding.config;

import com.holonplatform.multitenant.data.TenantDataSourceRegistry;
import com.holonplatform.multitenant.job.JobLock;
import com.holonplatform.multitenant.job.JobRunRecorder;
import com.holonplatform.multitenant.job.NoOpJobLock;
import com.holonplatform.multitenant.onboarding.TenantOnboardingService;
import com.holonplatform.multitenant.onboarding.TenantRepository;
import com.holonplatform.multitenant.onboarding.internal.StaleProvisioningReaper;
import com.holonplatform.multitenant.onboarding.internal.TenantLifecycleAuditRecorder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Spring Boot auto-configuration for the stale-provisioning reaper and the local lifecycle
 * audit recorder.
 *
 * <p>Registers:
 * <ul>
 *   <li>a fallback {@link JobLock} ({@link NoOpJobLock}) when no distributed lock implementation
 *       is present — a warning is logged because the reaper then runs on every instance;</li>
 *   <li>{@link StaleProvisioningReaper}, unless {@code holon.tenant.onboarding.reaper.enabled=false}
 *       or the application declares its own bean;</li>
 *   <li>{@link TenantLifecycleAuditRecorder}, which writes lifecycle events into the per-tenant
 *       {@code tenant_lifecycle_event} table. Only registered when {@code tenant-data} is on the
 *       classpath, because without it there is no tenant schema to write into.</li>
 * </ul>
 */
@AutoConfiguration
// Runs after JobLockAutoConfiguration so the configured JobLock (holon.tenant.job-lock.type)
// wins; this class's NoOpJobLock fallback then backs off.
@org.springframework.boot.autoconfigure.AutoConfigureAfter(name = {
		"com.holonplatform.multitenant.onboarding.config.TenantOnboardingAutoConfiguration",
		"com.holonplatform.multitenant.job.JobLockAutoConfiguration" })
@EnableConfigurationProperties(OnboardingReaperProperties.class)
@EnableScheduling
public class TenantProvisioningReaperAutoConfiguration {

	private static final Logger log = LoggerFactory.getLogger(TenantProvisioningReaperAutoConfiguration.class);

	@Bean
	@ConditionalOnMissingBean(JobLock.class)
	public JobLock tenantProvisioningJobLock() {
		return new NoOpJobLock();
	}

	@Bean
	@ConditionalOnMissingBean(StaleProvisioningReaper.class)
	@ConditionalOnProperty(prefix = "holon.tenant.onboarding.reaper", name = "enabled",
			havingValue = "true", matchIfMissing = true)
	public StaleProvisioningReaper staleProvisioningReaper(
			TenantOnboardingService onboardingService,
			TenantRepository tenantRepository,
			JobLock jobLock,
			OnboardingReaperProperties properties,
			ObjectProvider<JobRunRecorder> jobRunRecorder) {
		if (!jobLock.isDistributed()) {
			log.warn("Stale provisioning reaper is using the single-instance {} JobLock. In a "
					+ "multi-instance deployment register a distributed JobLock or disable the reaper "
					+ "with holon.tenant.onboarding.reaper.enabled=false.",
					jobLock.getClass().getSimpleName());
		}
		return new StaleProvisioningReaper(onboardingService, tenantRepository, jobLock,
				properties.getStaleAfter(), properties.getAbandonAfter(), properties.getLease(),
				jobRunRecorder.getIfAvailable(JobRunRecorder::noop));
	}

	/**
	 * Kept behind a class-presence condition so a shared-schema deployment without the optional
	 * {@code tenant-data} dependency still starts: there is no tenant schema to write lifecycle
	 * rows into in that case, and the condition is evaluated from annotation metadata before the
	 * {@code TenantDataSourceRegistry} type in the bean signature is resolved.
	 */
	@Configuration(proxyBeanMethods = false)
	@ConditionalOnClass(name = "com.holonplatform.multitenant.data.TenantDataSourceRegistry")
	static class TenantLifecycleAuditConfiguration {

		@Bean
		@ConditionalOnMissingBean(TenantLifecycleAuditRecorder.class)
		public TenantLifecycleAuditRecorder tenantLifecycleAuditRecorder(
				ObjectProvider<TenantDataSourceRegistry> registry) {
			return new TenantLifecycleAuditRecorder(registry.getIfAvailable());
		}
	}
}
