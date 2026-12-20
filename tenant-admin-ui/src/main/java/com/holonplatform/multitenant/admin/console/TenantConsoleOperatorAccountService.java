package com.holonplatform.multitenant.admin.console;

import java.util.Optional;

/**
 * Where the console's sign-in finds platform operator accounts.
 *
 * <p>Declare a bean of this type to keep operator credentials wherever the application keeps them -
 * a table of its own, an identity provider, a directory. Without one, the console adapts the
 * application's Spring Security {@code UserDetailsService} bean, which is what an application that
 * already authenticates its users has.
 *
 * <p>Implementations must answer an unknown identifier with an empty {@link Optional} rather than
 * by throwing: the sign-in service treats a thrown exception as an outage and an empty answer as a
 * wrong identifier, and the two must not be confused.
 */
@FunctionalInterface
public interface TenantConsoleOperatorAccountService {

	/**
	 * Finds the operator account with the given identifier.
	 *
	 * @param username the identifier submitted on the sign-in form (never {@code null})
	 * @return the account, or empty when no operator has that identifier
	 */
	Optional<TenantConsoleOperatorAccount> findByUsername(String username);
}
