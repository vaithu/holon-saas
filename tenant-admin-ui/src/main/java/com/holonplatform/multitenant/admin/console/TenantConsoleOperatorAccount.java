package com.holonplatform.multitenant.admin.console;

import java.util.Objects;
import java.util.Set;

/**
 * A platform operator account, as the console's sign-in needs to see one.
 *
 * <p>The record is deliberately the smallest thing authentication requires: an identifier, the
 * encoded password to verify against, whether the account may sign in at all, and the authorities
 * the authenticated principal carries. It carries no tenant on purpose - a platform operator acts
 * on the control plane, and binding a tenant to the principal would route every registry query to a
 * tenant schema where no registry exists.
 *
 * <p>Authorities are Spring Security authority strings, so {@code ROLE_PLATFORM_ADMIN} and
 * {@code PLATFORM_ADMIN} are both accepted by the platform's {@code TenantAdminAuthorizer}; which
 * one is required is the platform's configuration ({@code holon.tenant.admin.required-role}), not
 * the console's.
 *
 * @param username     the identifier the operator signs in with (never {@code null})
 * @param passwordHash the encoded password, in the format the application's {@code PasswordEncoder}
 *                     verifies (never {@code null})
 * @param enabled      whether the account may sign in; a locked, expired or disabled account is
 *                     refused here rather than after the password matched
 * @param authorities  the authorities granted to the authenticated principal (never {@code null})
 */
public record TenantConsoleOperatorAccount(String username, String passwordHash, boolean enabled,
		Set<String> authorities) {

	public TenantConsoleOperatorAccount {
		Objects.requireNonNull(username, "username must not be null");
		Objects.requireNonNull(passwordHash, "passwordHash must not be null");
		Objects.requireNonNull(authorities, "authorities must not be null");
		authorities = Set.copyOf(authorities);
	}
}
