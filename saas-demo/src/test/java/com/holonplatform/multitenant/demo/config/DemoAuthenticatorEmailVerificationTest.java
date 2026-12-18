package com.holonplatform.multitenant.demo.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.web.context.SecurityContextRepository;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.security.TenantUserDetails;
import com.holonplatform.multitenant.users.EmailNotVerifiedException;
import com.holonplatform.multitenant.users.EmailVerificationEnforcer;

/**
 * Email-verification enforcement at the demo's single credential-accepting login path.
 */
class DemoAuthenticatorEmailVerificationTest {

    private AuthenticationManager      authenticationManager;
    private SecurityContextRepository  securityContextRepository;
    private EmailVerificationEnforcer  emailVerificationEnforcer;
    private DemoAuthenticator          authenticator;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        authenticationManager = mock(AuthenticationManager.class);
        securityContextRepository = mock(SecurityContextRepository.class);
        emailVerificationEnforcer = mock(EmailVerificationEnforcer.class);
        authenticator = new DemoAuthenticator(authenticationManager, securityContextRepository,
                emailVerificationEnforcer);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private static Authentication authenticated(TenantUserDetails principal) {
        return UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of());
    }

    @Test
    @DisplayName("an unverified account is refused and no security context is established")
    void unverifiedAccount_isRefusedBeforeSessionIsEstablished() {
        TenantDetails tenant = TenantDetails.builder("acme").build();
        TenantUserDetails principal = TenantUserDetails.builder("alice@acme.test", tenant).build();
        when(authenticationManager.authenticate(any(Authentication.class)))
                .thenReturn(authenticated(principal));
        doThrow(new EmailNotVerifiedException())
                .when(emailVerificationEnforcer).checkAuthenticationAllowed(tenant, "alice@acme.test");

        assertThatThrownBy(() -> authenticator.login("acme", "alice@acme.test", "secret"))
                .isInstanceOf(EmailNotVerifiedException.class);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    @DisplayName("a verified account completes authentication")
    void verifiedAccount_completesAuthentication() {
        TenantDetails tenant = TenantDetails.builder("acme").build();
        TenantUserDetails principal = TenantUserDetails.builder("alice@acme.test", tenant).build();
        Authentication expected = authenticated(principal);
        when(authenticationManager.authenticate(any(Authentication.class))).thenReturn(expected);

        assertThat(authenticator.authenticate("acme", "alice@acme.test", "secret")).isSameAs(expected);
        verify(emailVerificationEnforcer).checkAuthenticationAllowed(tenant, "alice@acme.test");
    }

    @Test
    @DisplayName("the platform operator has no tenant membership and is not gated")
    void platformOperator_isNotGated() {
        // Spring Security's UserBuilder.build() returns UserDetails, not User.
        UserDetails operator = User.withUsername("operator@platform.test").password("x")
                .roles(PlatformAdmin.ROLE).build();
        Authentication expected = UsernamePasswordAuthenticationToken.authenticated(operator, null, List.of());
        when(authenticationManager.authenticate(any(Authentication.class))).thenReturn(expected);

        assertThat(authenticator.authenticate(PlatformAdmin.WORKSPACE, "operator@platform.test", "secret"))
                .isSameAs(expected);
        verify(emailVerificationEnforcer, never()).checkAuthenticationAllowed(any(), anyString());
    }
}
