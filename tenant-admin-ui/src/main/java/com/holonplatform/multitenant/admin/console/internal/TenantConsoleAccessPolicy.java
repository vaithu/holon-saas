package com.holonplatform.multitenant.admin.console.internal;

import java.util.Locale;
import java.util.Objects;

import com.holonplatform.multitenant.admin.console.TenantConsoleAuthorizer;
import com.iyensoft.vaadin.flow.components.AccessPolicy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The framework's {@code AccessPolicy} with the console's permissions answered by the console
 * authorizer.
 *
 * <p>The framework permits everything until an application installs a policy, which would leave the
 * console screens unguarded. This policy closes that hole for the console's own resource without
 * taking anything away from the application: a permission that is not about the console is passed
 * to the policy that was installed before, so an application's own rules keep working.
 *
 * <p>A denial is a refusal from the authorizer, which fails closed.
 */
public class TenantConsoleAccessPolicy implements AccessPolicy {

	private static final Logger log = LoggerFactory.getLogger(TenantConsoleAccessPolicy.class);

	private final AccessPolicy delegate;
	private final TenantConsoleAuthorizer authorizer;
	private final String resource;

	public TenantConsoleAccessPolicy(AccessPolicy delegate, TenantConsoleAuthorizer authorizer, String resource) {
		this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
		this.authorizer = Objects.requireNonNull(authorizer, "authorizer must not be null");
		this.resource = Objects.requireNonNull(resource, "resource must not be null");
	}

	/** The policy this one wraps: what a permission outside the console is still answered by. */
	AccessPolicy delegate() {
		return delegate;
	}

	@Override
	public boolean isPermitted(String permission) {
		if (permission == null) {
			return true;
		}
		String prefix = resource + ":";
		if (!permission.startsWith(prefix)) {
			return delegate.isPermitted(permission);
		}
		String operation = "console." + permission.substring(prefix.length()).toLowerCase(Locale.ROOT);
		try {
			authorizer.authorize(operation);
			return true;
		} catch (RuntimeException e) {
			log.debug("Console permission '{}' denied: {}", permission, e.getMessage());
			return false;
		}
	}
}
