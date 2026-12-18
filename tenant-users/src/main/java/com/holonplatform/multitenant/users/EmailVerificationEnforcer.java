package com.holonplatform.multitenant.users;

import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;

/**
 * Authentication gate that refuses an account whose email address has not been verified.
 *
 * <h2>Why the application's login path must call this</h2>
 * <p>The framework does not own the password store or the Spring Security
 * {@code UserDetailsService} — both are supplied by the application, as
 * {@code AccountCredentialsStore} is for sign-up. The credential check therefore happens in the
 * application's authentication path, and this is the framework's enforcement point that path
 * calls once the credentials have been accepted:
 * <pre>{@code
 * Authentication auth = authenticationManager.authenticate(request);
 * if (auth.getPrincipal() instanceof TenantAwareUserDetails principal) {
 *     enforcer.checkAuthenticationAllowed(principal.getTenantDetails(), principal.getUsername());
 * }
 * // only now establish the SecurityContext / session
 * }</pre>
 *
 * <p>Calling it <strong>after</strong> the password check is deliberate: checking before the
 * credentials are verified would answer "email not verified" for a wrong password as well,
 * turning the login form into an account-enumeration oracle. The gate itself is fail closed:
 * a missing membership or a lookup that cannot be evaluated refuses authentication.
 *
 * <p>The same rule is applied by {@code TenantUserServiceRoleResolver}, so an unverified user
 * resolves no role (and therefore holds no permission) even in an application that never calls
 * this class. Applications that do not use the tenant-user verification flow opt out explicitly
 * with {@code holon.tenant.users.email-verification.required=false}.
 */
public class EmailVerificationEnforcer {

	private static final Logger log = LoggerFactory.getLogger(EmailVerificationEnforcer.class);

	private final TenantUserService userService;
	private final boolean required;

	/** Creates an enforcer with enforcement enabled (the fail-closed default). */
	public EmailVerificationEnforcer(TenantUserService userService) {
		this(userService, true);
	}

	/**
	 * Creates an enforcer with explicit enforcement configuration.
	 *
	 * @param userService service used to read the membership's verification state; must not be null
	 * @param required    whether unverified accounts must be refused
	 */
	public EmailVerificationEnforcer(TenantUserService userService, boolean required) {
		this.userService = Objects.requireNonNull(userService, "userService must not be null");
		this.required = required;
	}

	/** Returns {@code true} when unverified accounts must be refused. */
	public boolean isRequired() {
		return required;
	}

	/**
	 * Verifies that the account may complete authentication.
	 *
	 * @param tenant the tenant the account authenticated against; must not be null
	 * @param email  the account's email/login name; must not be null
	 * @throws EmailNotVerifiedException if enforcement is required and the account's membership
	 *                                   is missing, removed or not email-verified, or its
	 *                                   verification state cannot be read
	 */
	public void checkAuthenticationAllowed(TenantDetails tenant, String email) {
		Objects.requireNonNull(tenant, "tenant must not be null");
		Objects.requireNonNull(email, "email must not be null");
		if (!required) {
			return;
		}
		boolean verified;
		try {
			// Login runs before any request tenant is bound (and before a principal exists), so
			// bind the tenant for the membership read; TenantContextTemplate restores whatever the
			// caller had bound once the read completes.
			verified = Boolean.TRUE.equals(TenantContextTemplate.call(tenant,
					() -> userService.isEmailVerified(tenant.tenantId(), email)));
		} catch (RuntimeException e) {
			// Fail closed: a lookup that cannot be answered is not a licence to sign the user in.
			log.warn("Could not resolve email-verification state in tenant '{}' — refusing authentication: {}",
					tenant.tenantId(), e.getClass().getSimpleName());
			throw new EmailNotVerifiedException();
		}
		if (!verified) {
			log.info("Refused authentication for an unverified email in tenant '{}'", tenant.tenantId());
			throw new EmailNotVerifiedException();
		}
	}
}
