package com.holonplatform.multitenant.admin.console.internal;

import java.util.Objects;

import com.holonplatform.multitenant.admin.console.TenantConsoleAuthorizer;
import com.holonplatform.multitenant.admin.service.TenantAdminAuthorizer;

/**
 * The console's default authorizer: it asks the platform's tenant-administration authorizer.
 *
 * <p>Delegating rather than re-implementing means the console is exactly as open as the platform's
 * own administration API: whoever may suspend a tenant through
 * {@code TenantAdminService} may suspend it from the console, and nothing else.
 */
public class DefaultTenantConsoleAuthorizer implements TenantConsoleAuthorizer {

	private final TenantAdminAuthorizer delegate;

	public DefaultTenantConsoleAuthorizer(TenantAdminAuthorizer delegate) {
		this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
	}

	@Override
	public void authorize(String operation) {
		delegate.authorize(operation);
	}
}
