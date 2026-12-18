package com.holonplatform.multitenant.data.config;

import com.holonplatform.multitenant.data.TenantDataSourceRegistry;
import com.holonplatform.multitenant.data.internal.TenantMigrationHealthIndicator;
import com.holonplatform.multitenant.data.internal.TenantPoolRegistryHealthIndicator;
import com.holonplatform.multitenant.data.migration.TenantSchemaInitializer;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * Spring Boot auto-configuration for the multi-tenant data layer's Actuator health indicators.
 *
 * <p>Separate from {@link TenantDataAutoConfiguration} for two reasons. The class-level
 * {@link ConditionalOnClass} is evaluated by name, so Spring Boot's health API — whose packages
 * moved between Boot 3 and Boot 4 — is never resolved when the health module is absent, and this
 * class is simply never loaded. And {@link ConditionalOnBean} is only reliable across
 * auto-configuration classes: a nested configuration class cannot see beans its own outer class
 * declares, because those bean definitions are not registered yet when the nested class is parsed.
 *
 * <p>Both indicators are observability only: neither opens pools, runs migrations or changes what
 * the application does.
 */
@AutoConfiguration(after = TenantDataAutoConfiguration.class)
@ConditionalOnClass(name = "org.springframework.boot.health.contributor.HealthIndicator")
public class TenantDataHealthAutoConfiguration {

	@Bean
	@ConditionalOnBean(TenantDataSourceRegistry.class)
	@ConditionalOnMissingBean(TenantPoolRegistryHealthIndicator.class)
	public TenantPoolRegistryHealthIndicator tenantPoolRegistryHealthIndicator(
			TenantDataSourceRegistry registry) {
		return new TenantPoolRegistryHealthIndicator(registry);
	}

	@Bean
	@ConditionalOnBean(TenantSchemaInitializer.class)
	@ConditionalOnMissingBean(TenantMigrationHealthIndicator.class)
	public TenantMigrationHealthIndicator tenantMigrationHealthIndicator(
			TenantSchemaInitializer initializer) {
		return new TenantMigrationHealthIndicator(initializer);
	}
}
