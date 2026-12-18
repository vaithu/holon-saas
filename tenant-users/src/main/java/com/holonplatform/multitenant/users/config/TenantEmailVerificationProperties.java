package com.holonplatform.multitenant.users.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Email-verification enforcement configuration for tenant users.
 *
 * <pre>
 * holon.tenant.users.email-verification.required=true
 * </pre>
 *
 * <p>Enforcement is the default. With {@code required=true}, an account whose email address has
 * not been verified is refused at authentication by
 * {@link com.holonplatform.multitenant.users.EmailVerificationEnforcer} and resolves no role in
 * {@code TenantUserServiceRoleResolver}. An application that does not use the verification flow
 * opts out explicitly with {@code required=false}; the check is then skipped and the previous
 * behaviour is restored.
 */
@ConfigurationProperties(prefix = "holon.tenant.users.email-verification")
public class TenantEmailVerificationProperties {

	/**
	 * Whether an unverified email address must prevent authentication and authorization.
	 * Default: {@code true} (fail closed).
	 */
	private boolean required = true;

	public boolean isRequired() {
		return required;
	}

	public void setRequired(boolean required) {
		this.required = required;
	}
}
