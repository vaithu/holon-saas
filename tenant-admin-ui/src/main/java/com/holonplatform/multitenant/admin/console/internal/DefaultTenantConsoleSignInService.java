package com.holonplatform.multitenant.admin.console.internal;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.holonplatform.multitenant.admin.console.TenantConsoleOperatorAccount;
import com.holonplatform.multitenant.admin.console.TenantConsoleOperatorAccountService;
import com.holonplatform.multitenant.admin.console.TenantConsoleSignInService;
import com.vaadin.flow.server.VaadinServletRequest;
import com.vaadin.flow.server.VaadinServletResponse;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.context.SecurityContextRepository;

/**
 * Verifies an operator's credentials and establishes the authenticated session.
 *
 * <h2>Why the principal is a plain Spring {@code User}</h2>
 * <p>A platform operator has no tenant. The tenant filters ask the principal for a tenant id and
 * bind nothing when it has none, which is what leaves the console's registry queries on the control
 * plane. A tenant-bound principal - a {@code TenantUserDetails}, for instance - would route them to
 * a tenant schema where no registry exists.
 *
 * <h2>Why an unknown identifier costs a password verification</h2>
 * <p>Answering "no such account" immediately would be faster than verifying a password, and that
 * difference is enough to enumerate operator accounts from the sign-in form. An unknown identifier
 * is therefore verified against a decoy hash encoded at startup.
 */
class DefaultTenantConsoleSignInService implements TenantConsoleSignInService {

	private static final Logger log = LoggerFactory.getLogger(DefaultTenantConsoleSignInService.class);

	private final TenantConsoleOperatorAccountService accounts;
	private final PasswordEncoder passwordEncoder;
	private final SecurityContextRepository securityContextRepository;

	/** Encoded once at startup, so an unknown identifier costs what a wrong password costs. */
	private final String decoyHash;

	DefaultTenantConsoleSignInService(TenantConsoleOperatorAccountService accounts, PasswordEncoder passwordEncoder,
			SecurityContextRepository securityContextRepository) {
		this.accounts = accounts;
		this.passwordEncoder = passwordEncoder;
		this.securityContextRepository = securityContextRepository;
		this.decoyHash = passwordEncoder.encode(UUID.randomUUID().toString());
	}

	@Override
	public boolean signIn(String username, String password) {
		if (username == null || username.isBlank() || password == null || password.isEmpty()) {
			return false;
		}
		Optional<TenantConsoleOperatorAccount> found = accounts.findByUsername(username.trim());
		if (found.isEmpty()) {
			passwordEncoder.matches(password, decoyHash);
			log.info("Refused a tenant console sign-in: no operator account has the submitted identifier.");
			return false;
		}
		TenantConsoleOperatorAccount account = found.get();
		if (!account.enabled()) {
			log.info("Refused a tenant console sign-in: the operator account is not enabled.");
			return false;
		}
		if (!passwordEncoder.matches(password, account.passwordHash())) {
			log.info("Refused a tenant console sign-in: the password did not match.");
			return false;
		}

		List<GrantedAuthority> authorities = account.authorities().stream().<GrantedAuthority>map(SimpleGrantedAuthority::new)
				.toList();
		Authentication authentication = UsernamePasswordAuthenticationToken
				.authenticated(new User(account.username(), "", authorities), null, authorities);
		SecurityContext context = SecurityContextHolder.createEmptyContext();
		context.setAuthentication(authentication);
		SecurityContextHolder.setContext(context);

		HttpServletRequest request = currentRequest();
		HttpServletResponse response = currentResponse();
		if (request != null && response != null) {
			// Without this the operator would be authenticated for exactly one round trip.
			securityContextRepository.saveContext(context, request, response);
		} else {
			log.warn("An operator was signed in outside a Vaadin request: the authentication will not survive it.");
		}
		log.info("Operator '{}' signed in to the tenant console.", account.username());
		return true;
	}

	@Override
	public void signOut() {
		HttpServletRequest request = currentRequest();
		HttpServletResponse response = currentResponse();
		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		if (request != null && response != null) {
			// Invalidates the session as well as clearing the context: a shared workstation must not
			// keep the operator's session alive behind the sign-out.
			new SecurityContextLogoutHandler().logout(request, response, authentication);
		}
		SecurityContextHolder.clearContext();
	}

	/** The request the sign-in happens in; {@code null} outside a Vaadin request. */
	protected HttpServletRequest currentRequest() {
		VaadinServletRequest request = VaadinServletRequest.getCurrent();
		return request == null ? null : request.getHttpServletRequest();
	}

	/** The response the sign-in happens in; {@code null} outside a Vaadin request. */
	protected HttpServletResponse currentResponse() {
		VaadinServletResponse response = VaadinServletResponse.getCurrent();
		return response == null ? null : response.getHttpServletResponse();
	}
}
