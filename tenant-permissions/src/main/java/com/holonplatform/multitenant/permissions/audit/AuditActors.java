package com.holonplatform.multitenant.permissions.audit;

import com.holonplatform.multitenant.permissions.SystemPermissionContext;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Resolves the actor recorded on {@link TenantAccessChangeEvent}s.
 *
 * <p>Bootstrap/seeding runs inside {@link SystemPermissionContext}, so it is attributed to
 * {@code "system"} even if an unrelated authentication happens to be present on the thread.
 */
public final class AuditActors {

    public static final String SYSTEM = "system";

    private AuditActors() {
    }

    public static String currentActor() {
        if (SystemPermissionContext.isSystemCall()) {
            return SYSTEM;
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) {
            return SYSTEM;
        }
        String name = auth.getName();
        return name != null && !name.isBlank() ? name : SYSTEM;
    }
}
