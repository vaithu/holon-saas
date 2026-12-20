package com.holonplatform.multitenant.admin.console;

/**
 * Authorization SPI of the tenant console: may the current caller perform this console operation?
 *
 * <p>Every console service call asks it before touching the registry, and the framework's
 * {@code AccessPolicy} asks it for the {@code tenants:*} permissions the screens are guarded with,
 * so hiding a button and refusing the work are the same decision. Implementations must fail closed:
 * throw an unchecked exception when no principal is bound or the caller lacks the right.
 *
 * <p>The default implementation delegates to the platform's
 * {@link com.holonplatform.multitenant.admin.service.TenantAdminAuthorizer}, which is a Spring
 * Security check for {@code holon.tenant.admin.required-role} (default {@code PLATFORM_ADMIN}).
 */
@FunctionalInterface
public interface TenantConsoleAuthorizer {

	/**
	 * Authorizes the named console operation for the current caller.
	 *
	 * @param operation logical operation name, e.g. {@code console.read} or {@code console.terminate}
	 * @throws RuntimeException when the caller is not authorized to perform the operation
	 */
	void authorize(String operation);

	/** An authorizer that refuses everything, used when no platform authorizer is available. */
	static TenantConsoleAuthorizer denyAll() {
		return operation -> {
			throw new SecurityException("The tenant console is not authorized: no TenantAdminAuthorizer "
					+ "bean is available, so every console operation is refused.");
		};
	}
}
