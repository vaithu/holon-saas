package com.holonplatform.multitenant.admin;

import com.holonplatform.multitenant.admin.internal.SpringSecurityTenantAdminAuthorizer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;

import static org.assertj.core.api.Assertions.*;

class SpringSecurityTenantAdminAuthorizerTest {

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static void authenticate(Object principal, boolean authenticated, String... authorities) {
        var auths = java.util.Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList();
        // The three-argument constructor yields an already-authenticated token and Spring Security
        // refuses setAuthenticated(true) on it; the two-argument one yields an unauthenticated token.
        var token = authenticated
                ? new UsernamePasswordAuthenticationToken(principal, "n/a", auths)
                : new UsernamePasswordAuthenticationToken(principal, "n/a");
        SecurityContextHolder.getContext().setAuthentication(token);
    }

    @Test
    @DisplayName("fails closed when no authentication is present")
    void deniesWhenNoAuthentication() {
        assertThatThrownBy(() -> new SpringSecurityTenantAdminAuthorizer().authorize("findAll"))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("fails closed for anonymous authentication")
    void deniesAnonymous() {
        SecurityContextHolder.getContext().setAuthentication(
                new AnonymousAuthenticationToken("key", "anonymousUser",
                        List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))));
        assertThatThrownBy(() -> new SpringSecurityTenantAdminAuthorizer().authorize("suspend"))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("fails closed for an unauthenticated token")
    void deniesUnauthenticated() {
        authenticate("admin", false, "PLATFORM_ADMIN");
        assertThatThrownBy(() -> new SpringSecurityTenantAdminAuthorizer().authorize("save"))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("denies when the required authority is missing")
    void deniesWrongAuthority() {
        authenticate("admin", true, "ROLE_USER");
        assertThatThrownBy(() -> new SpringSecurityTenantAdminAuthorizer().authorize("delete"))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("PLATFORM_ADMIN");
    }

    @Test
    @DisplayName("allows the configured authority")
    void allowsExactAuthority() {
        authenticate("admin", true, "PLATFORM_ADMIN");
        assertThatCode(() -> new SpringSecurityTenantAdminAuthorizer().authorize("findAll"))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("allows the ROLE_-prefixed form of the configured authority")
    void allowsRolePrefixedAuthority() {
        authenticate("admin", true, "ROLE_PLATFORM_ADMIN");
        assertThatCode(() -> new SpringSecurityTenantAdminAuthorizer().authorize("findAll"))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("honors a custom required role")
    void honorsCustomRole() {
        authenticate("ops", true, "ROLE_OPS_ADMIN");
        SpringSecurityTenantAdminAuthorizer authorizer = new SpringSecurityTenantAdminAuthorizer("OPS_ADMIN");
        assertThatCode(() -> authorizer.authorize("activate")).doesNotThrowAnyException();
        assertThat(authorizer.getRequiredAuthority()).isEqualTo("OPS_ADMIN");
    }
}
