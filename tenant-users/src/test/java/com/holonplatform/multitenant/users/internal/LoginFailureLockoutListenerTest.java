package com.holonplatform.multitenant.users.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.users.TenantUserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class LoginFailureLockoutListenerTest {

    private TenantUserService userService;
    private LoginFailureLockoutListener listener;

    @BeforeEach
    void setUp() {
        userService = mock(TenantUserService.class);
        listener = new LoginFailureLockoutListener(userService);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private static AuthenticationFailureBadCredentialsEvent event(String username) {
        return new AuthenticationFailureBadCredentialsEvent(
                new UsernamePasswordAuthenticationToken(username, "secret", List.of()),
                new BadCredentialsException("bad credentials"));
    }

    @Test
    @DisplayName("records a failed login for the tenant bound in TenantContext")
    void recordsFailureForBoundTenant() {
        TenantContext.set(TenantDetails.builder("acme").build());

        listener.onApplicationEvent(event("alice@acme.test"));

        verify(userService).recordFailedLogin("acme", "alice@acme.test");
    }

    @Test
    @DisplayName("ignores failures when no tenant is bound")
    void ignoresWhenNoTenantBound() {
        listener.onApplicationEvent(event("alice@acme.test"));

        verifyNoInteractions(userService);
    }

    @Test
    @DisplayName("never throws when recording the failure fails")
    void neverThrows() {
        TenantContext.set(TenantDetails.builder("acme").build());
        doThrow(new RuntimeException("db down")).when(userService).recordFailedLogin("acme", "alice@acme.test");

        assertThatCode(() -> listener.onApplicationEvent(event("alice@acme.test")))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("never throws for null event or blank username")
    void toleratesNullEventAndBlankUsername() {
        assertThatCode(() -> listener.onApplicationEvent(null)).doesNotThrowAnyException();

        TenantContext.set(TenantDetails.builder("acme").build());
        assertThatCode(() -> listener.onApplicationEvent(event(" "))).doesNotThrowAnyException();
        verifyNoInteractions(userService);
    }
}
