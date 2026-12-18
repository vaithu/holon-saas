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
 *
 * <p><strong>The registered bean is currently an application-facing catalogue that no framework
 * enforcement path consults at runtime.</strong> Quota limits are still resolved from the
 * {@code QuotaDefinition}s registered with {@code TenantQuotaService}, rate limits from the
 * {@code TenantRateLimiter.LimitDefinition}s, and features from
 * {@code TenantDetails#hasFeature}/{@link com.holonplatform.multitenant.TenantPlan#defaultFeatures()}.
 * Wiring the catalogue into enforcement needs product/policy decisions (key naming and units, a
 * rate limit's window, precedence against existing definitions, and missing-entry semantics) and
 * is intentionally deferred; see {@link PlanCatalogue}.
 */
@AutoConfiguration
public class PlanCatalogueAutoConfiguration {

	@Bean
	@ConditionalOnMissingBean(PlanCatalogue.class)
	public DefaultPlanCatalogue planCatalogue() {
		return DefaultPlanCatalogue.withTenantPlanDefaults();
	}
}
