package com.holonplatform.multitenant.admin.console.internal;

import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

import com.holonplatform.multitenant.admin.console.TenantConsoleOperatorAccount;
import com.holonplatform.multitenant.admin.console.TenantConsoleOperatorAccountService;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

/**
 * The default {@link TenantConsoleOperatorAccountService}: the application's own Spring Security
 * {@code UserDetailsService}, adapted to what the console's sign-in needs.
 *
 * <p>This is the default because an application that already authenticates users has that bean, and
 * asking it for an operator costs the application nothing. An application that keeps operator
 * accounts somewhere else declares its own {@link TenantConsoleOperatorAccountService} bean, which
 * this one then backs off from.
 *
 * <p>A {@link UsernameNotFoundException} becomes an empty answer rather than a failure: to the
 * sign-in it is simply an identifier nobody holds, and it must not be distinguishable from a wrong
 * password.
 */
class SpringUserDetailsOperatorAccountService implements TenantConsoleOperatorAccountService {

	private final UserDetailsService userDetailsService;

	SpringUserDetailsOperatorAccountService(UserDetailsService userDetailsService) {
		this.userDetailsService = userDetailsService;
	}

	@Override
	public Optional<TenantConsoleOperatorAccount> findByUsername(String username) {
		if (username == null || username.isBlank()) {
			return Optional.empty();
		}
		UserDetails details;
		try {
			details = userDetailsService.loadUserByUsername(username.trim());
		} catch (UsernameNotFoundException e) {
			return Optional.empty();
		}
		if (details == null) {
			// Not the documented contract, but a service that answers null must not become a sign-in
			// that authenticates nobody and reports an error.
			return Optional.empty();
		}
		Set<String> authorities = new LinkedHashSet<>();
		for (GrantedAuthority authority : details.getAuthorities()) {
			authorities.add(authority.getAuthority());
		}
		// Every Spring flag that means "may not sign in" is folded into one: the console has no
		// reason to distinguish an expired account from a locked one, and refusing them all here
		// keeps the refusal before any password is verified.
		boolean enabled = details.isEnabled() && details.isAccountNonExpired() && details.isAccountNonLocked()
				&& details.isCredentialsNonExpired();
		// A provider that answers no password (an external identity provider, for instance) cannot
		// be verified here: the empty hash never matches, which refuses the sign-in rather than
		// letting it through.
		String passwordHash = details.getPassword() == null ? "" : details.getPassword();
		return Optional.of(
				new TenantConsoleOperatorAccount(details.getUsername(), passwordHash, enabled, authorities));
	}
}
