package com.holonplatform.multitenant.plan;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * Spring Boot auto-configuration for the plan/entitlement catalogue.
 *
 * <p>Registers a {@link DefaultPlanCatalogue} seeded from {@link com.holonplatform.multitenant.TenantPlan}
 * defaults unless the application (or another module) already provides a
 * {@link PlanCatalogue} bean. The bean is exposed with its concrete type
 * ({@link DefaultPlanCatalogue}) so applications can inject and configure it directly
 * ({@code setPlan}, {@code setTenantOverride}) without a cast.
 */
@AutoConfiguration
public class PlanCatalogueAutoConfiguration {

	@Bean
	@ConditionalOnMissingBean(PlanCatalogue.class)
	public DefaultPlanCatalogue planCatalogue() {
		return DefaultPlanCatalogue.withTenantPlanDefaults();
	}
}
