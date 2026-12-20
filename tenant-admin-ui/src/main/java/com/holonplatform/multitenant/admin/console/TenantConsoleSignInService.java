package com.holonplatform.multitenant.admin.console;

/**
 * Signs platform operators in and out.
 *
 * <p>Authentication only. Whether a signed-in caller may administer tenants is a separate decision
 * that stays with {@link TenantConsoleAuthorizer} and the platform's {@code TenantAdminAuthorizer},
 * so signing in successfully never grants the console.
 *
 * <p>A successful {@link #signIn(String, String)} establishes the authentication for the current
 * request and stores it in the session through the application's {@code SecurityContextRepository},
 * so it survives the next request. The principal carries no tenant: an operator administers the
 * control plane, and a tenant-bound principal would route the registry queries to a tenant schema.
 */
public interface TenantConsoleSignInService {

	/**
	 * Verifies the submitted credentials and, when they are valid, signs the operator in.
	 *
	 * <p>Every refusal - unknown identifier, wrong password, disabled account, blank input - is
	 * answered with {@code false} and no authentication is established, so the caller cannot tell
	 * the refusals apart and a caller cannot learn which operator accounts exist.
	 *
	 * @param username the identifier submitted on the sign-in form
	 * @param password the password submitted on the sign-in form
	 * @return whether the operator was signed in
	 */
	boolean signIn(String username, String password);

	/**
	 * Signs the current caller out: the session is invalidated and the security context cleared.
	 * Calling it for a caller who is not signed in does nothing.
	 */
	void signOut();
}
