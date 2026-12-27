package com.holonplatform.multitenant.admin.console.internal;

import com.holonplatform.multitenant.admin.TenantAdminAutoConfiguration;
import com.holonplatform.multitenant.admin.console.TenantConsoleAuthorizer;
import com.holonplatform.multitenant.admin.console.TenantConsoleExportHandler;
import com.holonplatform.multitenant.admin.console.TenantConsoleProperties;
import com.holonplatform.multitenant.admin.console.TenantConsoleService;
import com.holonplatform.multitenant.admin.lifecycle.TenantLifecycleAutoConfiguration;
import com.holonplatform.multitenant.admin.lifecycle.TenantLifecycleProperties;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingService;
import com.holonplatform.multitenant.admin.service.TenantAdminAuthorizer;
import com.holonplatform.multitenant.admin.service.TenantAdminService;
import com.holonplatform.multitenant.job.JobRunRecorder;
import com.holonplatform.multitenant.onboarding.TenantOnboardingService;
import com.holonplatform.multitenant.onboarding.config.TenantOnboardingAutoConfiguration;
import com.iyensoft.vaadin.flow.components.AccessPolicy;
import com.vaadin.flow.router.RouterLayout;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;

/**
 * Auto-configuration of the tenant console.
 *
 * <p>Adding the dependency changes nothing until the application sets
 * {@code holon.tenant.console.layout}: the routes are registered by
 * {@link TenantConsoleRouteRegistrar}, which is only created for a layout that exists. Every bean
 * here backs off when the application declares its own.
 */
@AutoConfiguration(after = { TenantAdminAutoConfiguration.class, TenantLifecycleAutoConfiguration.class,
		TenantOnboardingAutoConfiguration.class })
@ConditionalOnProperty(prefix = "holon.tenant.console", name = "enabled", havingValue = "true",
		matchIfMissing = true)
@EnableConfigurationProperties(TenantConsoleProperties.class)
public class TenantConsoleAutoConfiguration {

	private static final Logger log = LoggerFactory.getLogger(TenantConsoleAutoConfiguration.class);

	/**
	 * The console's authorizer. Without a platform authorizer there is nobody to ask, so every
	 * console operation is refused - the console is never left open by default.
	 */
	@Bean
	@ConditionalOnMissingBean(TenantConsoleAuthorizer.class)
	public TenantConsoleAuthorizer tenantConsoleAuthorizer(ObjectProvider<TenantAdminAuthorizer> adminAuthorizer) {
		TenantAdminAuthorizer delegate = adminAuthorizer.getIfAvailable();
		if (delegate == null) {
			log.warn("No TenantAdminAuthorizer bean is available: the tenant console refuses every operation. "
					+ "Declare a TenantAdminAuthorizer bean, or a TenantConsoleAuthorizer bean of your own.");
			return TenantConsoleAuthorizer.denyAll();
		}
		return new DefaultTenantConsoleAuthorizer(delegate);
	}

	/**
	 * The console service, over the platform's own services. It is only created when the whole
	 * platform it needs is present; otherwise the console stays unregistered rather than failing
	 * at startup with an unsatisfied dependency.
	 */
	@Bean
	@ConditionalOnMissingBean(TenantConsoleService.class)
	@ConditionalOnBean({ EntityManagerFactory.class, TenantAdminService.class, TenantOnboardingService.class,
			TenantOffboardingService.class })
	public TenantConsoleService tenantConsoleService(EntityManagerFactory entityManagerFactory,
			TenantAdminService adminService, TenantOnboardingService onboardingService,
			TenantOffboardingService offboardingService, TenantLifecycleProperties lifecycleProperties,
			TenantConsoleAuthorizer authorizer, ObjectProvider<TenantConsoleExportHandler> exportHandler,
			ObjectProvider<PlanChangeSupport> planChange, ObjectProvider<AuditSupport> audit,
			ObjectProvider<BillingSupport> billing, ObjectProvider<QuotaSupport> quota,
			ObjectProvider<JobRunRecorder> jobRunRecorder, ObjectProvider<UpgradeCheckoutSupport> checkout,
			ObjectProvider<PaymentOperationsSupport> payments, ObjectProvider<DunningSupport> dunning) {
		EntityManager entityManager = SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory);
		return new DefaultTenantConsoleService(entityManager, adminService, onboardingService, offboardingService,
				lifecycleProperties, authorizer, exportHandler.getIfAvailable(), planChange.getIfAvailable(),
				audit.getIfAvailable(), billing.getIfAvailable(), quota.getIfAvailable(),
				jobRunRecorder.getIfAvailable(JobRunRecorder::noop), checkout.getIfAvailable(),
				payments.getIfAvailable(), dunning.getIfAvailable());
	}

	/**
	 * Closes the framework's default "everything is permitted" policy for the console's own
	 * permissions, once the application has had the chance to install a policy of its own.
	 */
	@Bean
	@ConditionalOnBean(TenantConsoleService.class)
	public ApplicationListener<ApplicationReadyEvent> tenantConsoleAccessPolicyInstaller(
			TenantConsoleAuthorizer authorizer) {
		return event -> {
			AccessPolicy current = AccessPolicy.current();
			// A context restart must not stack wrappers: the previous policy is unwrapped so the
			// application keeps exactly the policy it installed.
			AccessPolicy delegate = current instanceof TenantConsoleAccessPolicy console ? console.delegate()
					: current;
			AccessPolicy.use(new TenantConsoleAccessPolicy(delegate, authorizer, TenantConsoleService.RESOURCE));
		};
	}
}
