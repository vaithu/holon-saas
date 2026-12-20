package com.holonplatform.multitenant.admin.console.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.Set;

import com.holonplatform.multitenant.admin.console.TenantConsoleOperatorAccount;
import com.holonplatform.multitenant.admin.console.TenantConsoleOperatorAccountService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.SecurityContextRepository;

/**
 * What signing an operator in must and must not do.
 *
 * <p>The refusals are the interesting half: none of them may leave an authentication behind, none
 * may reach the session, and none may be cheaper than verifying a password - a sign-in that answers
 * "no such account" faster than "wrong password" tells an attacker which operator accounts exist.
 */
class DefaultTenantConsoleSignInServiceTest {

	private static final String USERNAME = "ops@platform.example";
	private static final String PASSWORD = "correct horse";
	private static final String HASH = "{bcrypt}encoded";
	private static final String DECOY = "{bcrypt}decoy";

	private final TenantConsoleOperatorAccountService accounts = mock(TenantConsoleOperatorAccountService.class);
	private final PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
	private final SecurityContextRepository securityContextRepository = mock(SecurityContextRepository.class);
	private final HttpServletRequest request = mock(HttpServletRequest.class);
	private final HttpServletResponse response = mock(HttpServletResponse.class);

	private DefaultTenantConsoleSignInService signIn;

	@BeforeEach
	void setUp() {
		SecurityContextHolder.clearContext();
		// The service encodes a decoy hash when it is built, so the encoder is stubbed first.
		when(passwordEncoder.encode(anyString())).thenReturn(DECOY);
		signIn = new DefaultTenantConsoleSignInService(accounts, passwordEncoder, securityContextRepository) {

			@Override
			protected HttpServletRequest currentRequest() {
				return request;
			}

			@Override
			protected HttpServletResponse currentResponse() {
				return response;
			}
		};
	}

	@AfterEach
	void tearDown() {
		SecurityContextHolder.clearContext();
	}

	@Test
	void validCredentialsEstablishAnAuthenticatedSession() {
		given(operator(true));

		assertThat(signIn.signIn("  " + USERNAME + "  ", PASSWORD)).isTrue();

		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		assertThat(authentication).isNotNull();
		assertThat(authentication.isAuthenticated()).isTrue();
		assertThat(authentication.getName()).isEqualTo(USERNAME);
		assertThat(authentication.getAuthorities()).extracting(GrantedAuthority::getAuthority)
				.containsExactly("ROLE_PLATFORM_ADMIN");
		// A plain Spring user: a tenant-bound principal would route the registry queries to a
		// tenant schema, where no registry exists.
		assertThat(authentication.getPrincipal()).isInstanceOf(User.class);
		verify(securityContextRepository).saveContext(any(SecurityContext.class), eq(request), eq(response));
	}

	@Test
	void aWrongPasswordLeavesNoAuthentication() {
		given(operator(true));

		assertThat(signIn.signIn(USERNAME, "wrong")).isFalse();

		assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
		verifyNoInteractions(securityContextRepository);
	}

	@Test
	void anUnknownIdentifierCostsTheSameAsAWrongPassword() {
		when(accounts.findByUsername(USERNAME)).thenReturn(Optional.empty());

		assertThat(signIn.signIn(USERNAME, PASSWORD)).isFalse();

		// Verified against the decoy rather than answered immediately.
		verify(passwordEncoder).matches(PASSWORD, DECOY);
		assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
		verifyNoInteractions(securityContextRepository);
	}

	@Test
	void aDisabledAccountIsRefusedBeforeThePasswordIsVerified() {
		given(operator(false));

		assertThat(signIn.signIn(USERNAME, PASSWORD)).isFalse();

		verify(passwordEncoder, never()).matches(PASSWORD, HASH);
		assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
	}

	@Test
	void blankInputIsRefusedWithoutLookingUpAnAccount() {
		assertThat(signIn.signIn(null, PASSWORD)).isFalse();
		assertThat(signIn.signIn("   ", PASSWORD)).isFalse();
		assertThat(signIn.signIn(USERNAME, null)).isFalse();
		assertThat(signIn.signIn(USERNAME, "")).isFalse();

		verifyNoInteractions(accounts);
	}

	@Test
	void outsideAVaadinRequestNothingIsStoredButTheCallerIsStillSignedIn() {
		given(operator(true));
		DefaultTenantConsoleSignInService withoutRequest = new DefaultTenantConsoleSignInService(accounts,
				passwordEncoder, securityContextRepository) {

			@Override
			protected HttpServletRequest currentRequest() {
				return null;
			}

			@Override
			protected HttpServletResponse currentResponse() {
				return null;
			}
		};

		assertThat(withoutRequest.signIn(USERNAME, PASSWORD)).isTrue();

		assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
		verifyNoInteractions(securityContextRepository);
	}

	@Test
	void signingOutInvalidatesTheSessionAndClearsTheContext() {
		SecurityContextHolder.getContext()
				.setAuthentication(UsernamePasswordAuthenticationToken.authenticated("someone", null, Set.of()));
		HttpSession session = mock(HttpSession.class);
		when(request.getSession(false)).thenReturn(session);

		signIn.signOut();

		verify(session).invalidate();
		assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
	}

	private void given(TenantConsoleOperatorAccount account) {
		when(accounts.findByUsername(USERNAME)).thenReturn(Optional.of(account));
		when(passwordEncoder.matches(PASSWORD, HASH)).thenReturn(true);
	}

	private static TenantConsoleOperatorAccount operator(boolean enabled) {
		return new TenantConsoleOperatorAccount(USERNAME, HASH, enabled, Set.of("ROLE_PLATFORM_ADMIN"));
	}
}
