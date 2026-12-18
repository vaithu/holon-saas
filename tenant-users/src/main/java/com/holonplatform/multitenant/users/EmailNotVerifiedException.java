package com.holonplatform.multitenant.users;

import org.springframework.security.core.AuthenticationException;

/**
 * Thrown when authentication is refused because the account's email address has not been
 * verified.
 *
 * <p>Raised only when email-verification enforcement is active (the default, see
 * {@code holon.tenant.users.email-verification.required}) and only <em>after</em> the supplied
 * credentials have been verified — never before — so a caller who does not know the password
 * cannot use it to discover whether an account exists.
 *
 * <p>It extends Spring Security's {@link AuthenticationException} so an application's existing
 * login-failure handling treats it as a failed login rather than an unexpected server error,
 * while staying distinct from {@code BadCredentialsException} so callers can tell the user the
 * reason the login was refused.
 */
public class EmailNotVerifiedException extends AuthenticationException {

	private static final long serialVersionUID = 1L;

	/** Generic message: deliberately carries no account or tenant details. */
	public static final String DEFAULT_MESSAGE = "The account's email address has not been verified";

	public EmailNotVerifiedException() {
		super(DEFAULT_MESSAGE);
	}

	public EmailNotVerifiedException(String message) {
		super(message);
	}
}
