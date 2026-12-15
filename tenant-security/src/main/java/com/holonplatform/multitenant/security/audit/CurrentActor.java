package com.holonplatform.multitenant.security.audit;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Resolves the actor recorded on identity audit entries.
 *
 * <p>This deliberately does not reuse {@code TenantSecurityContextHolder.getPrincipalName()},
 * which casts the Spring principal to {@code String} and throws for object principals such as
 * {@code TenantUserDetails} or an API key principal.
 */
public final class CurrentActor {

    /** Actor used when nothing is authenticated (bootstrap, events, background jobs). */
    public static final String SYSTEM = "system";

    private CurrentActor() {
    }

    public static String name() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) {
            return SYSTEM;
        }
        String name = auth.getName();
        return name != null && !name.isBlank() ? name : SYSTEM;
    }
}
