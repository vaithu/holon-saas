package com.holonplatform.multitenant.users.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.users.TenantUserService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationListener;
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent;

import java.util.Objects;

/**
 * Spring Security listener that feeds bad-credentials failures into
 * {@link TenantUserService#recordFailedLogin(String, String)}.
 *
 * <p>The tenant is taken from {@link TenantContext} (bind it for tenant-scoped login endpoints).
 * When no tenant is bound — e.g. a platform-wide login route — the failure is ignored because
 * there is no tenant membership to attribute it to.
 *
 * <p>This listener must never break the authentication failure handling itself: any failure while
 * recording the attempt is swallowed and logged at debug level.
 */
public class LoginFailureLockoutListener implements ApplicationListener<AuthenticationFailureBadCredentialsEvent> {

    private static final Logger log = LoggerFactory.getLogger(LoginFailureLockoutListener.class);

    private final TenantUserService userService;

    public LoginFailureLockoutListener(TenantUserService userService) {
        this.userService = Objects.requireNonNull(userService, "userService must not be null");
    }

    @Override
    public void onApplicationEvent(AuthenticationFailureBadCredentialsEvent event) {
        try {
            if (event == null || event.getAuthentication() == null) {
                return;
            }
            String tenantId = TenantContext.currentTenantId().orElse(null);
            if (tenantId == null || tenantId.isBlank()) {
                return;
            }
            String username = event.getAuthentication().getName();
            if (username == null || username.isBlank()) {
                return;
            }
            userService.recordFailedLogin(tenantId, username);
        } catch (RuntimeException e) {
            // Never propagate: an authentication failure must still be reported as a normal bad
            // credentials failure even if lockout bookkeeping cannot be persisted.
            log.debug("Could not record login failure for lockout", e);
        }
    }
}
