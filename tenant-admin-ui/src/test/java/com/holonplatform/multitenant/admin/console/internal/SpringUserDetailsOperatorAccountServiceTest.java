package com.holonplatform.multitenant.admin.console.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Optional;

import com.holonplatform.multitenant.admin.console.TenantConsoleOperatorAccount;

import org.junit.jupiter.api.Test;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

/**
 * The default operator account source: the application's own {@code UserDetailsService}.
 *
 * <p>Two things matter here. An unknown identifier must read as an empty answer rather than as a
 * failure, because the sign-in treats the two differently. And every Spring flag that forbids
 * signing in must arrive as "not enabled", so the refusal happens before a password is verified.
 */
class SpringUserDetailsOperatorAccountServiceTest {

	private final UserDetailsService userDetailsService = mock(UserDetailsService.class);

	private final SpringUserDetailsOperatorAccountService accounts = new SpringUserDetailsOperatorAccountService(
			userDetailsService);

	@Test
	void theApplicationsUserDetailsBecomeAnOperatorAccount() {
		UserDetails details = User.withUsername("ops@platform.example").password("{bcrypt}hash")
				.roles("PLATFORM_ADMIN").build();
		when(userDetailsService.loadUserByUsername("ops@platform.example")).thenReturn(details);

		Optional<TenantConsoleOperatorAccount> account = accounts.findByUsername("  ops@platform.example  ");

		assertThat(account).isPresent().get().satisfies(operator -> {
			assertThat(operator.username()).isEqualTo("ops@platform.example");
			assertThat(operator.passwordHash()).isEqualTo("{bcrypt}hash");
			assertThat(operator.enabled()).isTrue();
			assertThat(operator.authorities()).containsExactly("ROLE_PLATFORM_ADMIN");
		});
	}

	@Test
	void anUnknownIdentifierIsAnEmptyAnswer() {
		when(userDetailsService.loadUserByUsername("nobody@platform.example"))
				.thenThrow(new UsernameNotFoundException("no such user"));

		assertThat(accounts.findByUsername("nobody@platform.example")).isEmpty();
	}

	@Test
	void aBlankIdentifierIsNotEvenLookedUp() {
		assertThat(accounts.findByUsername(null)).isEmpty();
		assertThat(accounts.findByUsername("   ")).isEmpty();

		verifyNoInteractions(userDetailsService);
	}

	@Test
	void everyFlagThatForbidsSigningInArrivesAsNotEnabled() {
		assertThat(enabled(User.withUsername("a").password("h").roles("PLATFORM_ADMIN").disabled(true).build()))
				.isFalse();
		assertThat(enabled(User.withUsername("b").password("h").roles("PLATFORM_ADMIN").accountLocked(true).build()))
				.isFalse();
		assertThat(enabled(User.withUsername("c").password("h").roles("PLATFORM_ADMIN").accountExpired(true).build()))
				.isFalse();
		assertThat(enabled(
				User.withUsername("d").password("h").roles("PLATFORM_ADMIN").credentialsExpired(true).build()))
				.isFalse();
	}

	@Test
	void aProviderThatAnswersNullIsAnEmptyAnswer() {
		when(userDetailsService.loadUserByUsername("ghost@platform.example")).thenReturn(null);

		assertThat(accounts.findByUsername("ghost@platform.example")).isEmpty();
	}

	private boolean enabled(UserDetails details) {
		when(userDetailsService.loadUserByUsername(details.getUsername())).thenReturn(details);
		return accounts.findByUsername(details.getUsername()).orElseThrow().enabled();
	}
}
