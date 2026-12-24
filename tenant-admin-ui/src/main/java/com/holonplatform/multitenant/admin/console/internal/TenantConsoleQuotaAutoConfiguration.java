package com.holonplatform.multitenant.admin.console.internal;

import com.holonplatform.multitenant.quotas.TenantQuotaService;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * The quota half of the console: what a tenant uses against the limits its plan sets.
 *
 * <p>Kept apart from {@link TenantConsoleAutoConfiguration} because the quota module is an optional
 * dependency: this class is only loaded when the quota types are on the classpath, so the console
 * itself never has to resolve them.
 */
@AutoConfiguration(afterName = { "com.holonplatform.multitenant.quotas.config.TenantQuotaAutoConfiguration",
		"com.holonplatform.multitenant.admin.console.internal.TenantConsoleAutoConfiguration" })
@ConditionalOnClass(TenantQuotaService.class)
public class TenantConsoleQuotaAutoConfiguration {

	@Bean
	@ConditionalOnMissingBean(QuotaSupport.class)
	@ConditionalOnBean(TenantQuotaService.class)
	public QuotaSupport tenantQuotaSupport(TenantQuotaService quotaService) {
		return new TenantQuotaSupport(quotaService);
	}
}
