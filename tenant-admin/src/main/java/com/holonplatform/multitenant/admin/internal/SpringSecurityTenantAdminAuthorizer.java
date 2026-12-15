package com.holonplatform.multitenant.admin.internal;

import com.holonplatform.multitenant.admin.service.TenantAdminAuthorizer;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Objects;

/**
 * Default {@link TenantAdminAuthorizer} backed by Spring Security's {@code SecurityContextHolder}.
 *
 * <p>Requires an authenticated, non-anonymous principal holding the authority configured by
 * {@code holon.tenant.admin.required-role} (default {@code PLATFORM_ADMIN}). Both the exact
 * authority and its Spring Security {@code ROLE_}-prefixed form are accepted, so a principal
 * built with {@code User.withUsername(...).roles("PLATFORM_ADMIN")} (authority
 * {@code ROLE_PLATFORM_ADMIN}) and one built with {@code authorities("PLATFORM_ADMIN")} both
 * work.</p>
 *
 * <p>Fails closed: if there is no authentication, the authentication is not authenticated, it is
 * an {@link AnonymousAuthenticationToken}, or the authority is missing, an
 * {@link AccessDeniedException} is thrown.</p>
 */
public class SpringSecurityTenantAdminAuthorizer implements TenantAdminAuthorizer {

    /** Default authority name required for tenant administration. */
    public static final String DEFAULT_REQUIRED_ROLE = "PLATFORM_ADMIN";

    private final String requiredAuthority;

    public SpringSecurityTenantAdminAuthorizer() {
        this(DEFAULT_REQUIRED_ROLE);
    }

    /**
     * @param requiredRole authority required for platform tenant administration; must not be
     *                     null or blank
     */
    public SpringSecurityTenantAdminAuthorizer(String requiredRole) {
        Objects.requireNonNull(requiredRole, "requiredRole must not be null");
        if (requiredRole.isBlank()) {
            throw new IllegalArgumentException("requiredRole must not be blank");
        }
        this.requiredAuthority = requiredRole.trim();
    }

    /** Returns the configured required authority. */
    public String getRequiredAuthority() {
        return requiredAuthority;
    }

    @Override
    public void authorize(String operation) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            throw new AccessDeniedException(
                    "Tenant administration operation '" + operation + "' requires an authenticated principal"
                            + " with authority '" + requiredAuthority + "'");
        }
        for (GrantedAuthority authority : authentication.getAuthorities()) {
            String value = authority.getAuthority();
            if (requiredAuthority.equals(value) || ("ROLE_" + requiredAuthority).equals(value)) {
                return;
            }
        }
        throw new AccessDeniedException(
                "Tenant administration operation '" + operation + "' requires authority '"
                        + requiredAuthority + "'");
    }
}
