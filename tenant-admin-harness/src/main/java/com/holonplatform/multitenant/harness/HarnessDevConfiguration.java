package com.holonplatform.multitenant.harness;

import com.holonplatform.multitenant.admin.service.TenantAdminAuthorizer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Development-only wiring the harness has to supply because it is not a real platform console
 * application.
 *
 * <p>The one thing here is the authorizer. The platform's default
 * ({@code SpringSecurityTenantAdminAuthorizer}) fails closed without an authenticated principal
 * holding {@code PLATFORM_ADMIN}, and this harness has no security at all - it exists so the
 * console's screens can be driven in a browser. Permitting every operation here is exactly what
 * makes the harness unusable as a template for a real deployment: an application replaces this bean
 * with its own authorizer, or with Spring Security in place.
 *
 * <p>There is deliberately no {@code TenantUserRoleResolver} here any more: the harness seeds tenant
 * users, so tenant-users contributes the real one, and a deny-all bean declared here would only
 * shadow it.
 */
@Configuration
public class HarnessDevConfiguration {

	private static final Logger log = LoggerFactory.getLogger(HarnessDevConfiguration.class);

	/**
	 * Only while the console's sign-in is off. With it on, the platform's own authorizer is what the
	 * console asks, and it refuses anyone who is not an authenticated {@code PLATFORM_ADMIN} - which
	 * is exactly what the sign-in tests have to see.
	 */
	@Bean
	@ConditionalOnProperty(prefix = "holon.tenant.console", name = "sign-in-enabled", havingValue = "false",
			matchIfMissing = true)
	public TenantAdminAuthorizer devTenantAdminAuthorizer() {
		log.warn("Tenant administration is UNAUTHENTICATED in this harness: every tenant operation is permitted.");
		return operation -> {
			// Permitted: this is the development harness, not a deployment.
		};
	}
}
