package com.holonplatform.multitenant.admin.console.internal;

import com.holonplatform.multitenant.admin.console.TenantConsoleProperties;
import com.holonplatform.multitenant.admin.console.TenantConsoleService;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Registers the console's views into the layout the application named.
 *
 * <p>Separate from {@link TenantConsoleAutoConfiguration} because the registrar needs the views,
 * and the views are the screens themselves: the skeleton of the module can be built and tested
 * without them.
 */
@AutoConfiguration(after = TenantConsoleAutoConfiguration.class)
@ConditionalOnProperty(prefix = "holon.tenant.console", name = "enabled", havingValue = "true",
		matchIfMissing = true)
@ConditionalOnBean(TenantConsoleService.class)
@EnableConfigurationProperties(TenantConsoleProperties.class)
public class TenantConsoleRoutesAutoConfiguration {

	/**
	 * The route registrar. It registers nothing until {@code holon.tenant.console.layout} names a
	 * layout of the application, and fails at service init when that name is not a layout.
	 */
	@Bean
	@ConditionalOnMissingBean(TenantConsoleRouteRegistrar.class)
	public TenantConsoleRouteRegistrar tenantConsoleRouteRegistrar(TenantConsoleProperties properties) {
		return new TenantConsoleRouteRegistrar(properties);
	}
}
