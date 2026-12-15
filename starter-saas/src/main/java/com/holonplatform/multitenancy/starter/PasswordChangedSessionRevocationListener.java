package com.holonplatform.multitenancy.starter;

import com.holonplatform.multitenant.signup.password.PasswordChangedEvent;
import com.holonplatform.multitenant.security.session.TenantSessionRevocationHooks;
import com.holonplatform.multitenant.users.TenantUser;
import com.holonplatform.multitenant.users.TenantUserService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;

import java.util.Objects;
import java.util.Optional;

/**
 * Revokes a user's live sessions after their password changes.
 *
 * <h2>Why this lives in the starter</h2>
 * <p>{@code tenant-signup} owns password changes and {@code tenant-security} owns session
 * revocation, and neither depends on the other — wiring them directly would couple two modules
 * that are independently useful. The starter already aggregates both, so it is the natural place
 * to close the loop: {@code tenant-signup} publishes {@link PasswordChangedEvent} and this
 * listener turns it into {@link TenantSessionRevocationHooks#onPasswordChanged(String, String)}.
 *
 * <p>Without it a password change after a suspected compromise leaves every existing session
 * valid until it expires on its own — the change looks effective but is not.
 *
 * <h2>Which key sessions are revoked by</h2>
 * <p>Sessions are registered under the authenticated principal name
 * ({@code Authentication#getName()}), which an application may set to the email or to the
 * {@code tenant_users} id. Both candidates are therefore revoked: a session carries exactly one
 * principal name, so at most one of the two calls matches anything and at most one audit entry
 * is written.
 *
 * <h2>Failure policy</h2>
 * <p>The password has already changed by the time this runs. A failure here is logged, never
 * propagated — revoking sessions is a hardening step, not a reason to report a successful
 * password change as failed.
 */
public class PasswordChangedSessionRevocationListener {

    private static final Logger log = LoggerFactory.getLogger(PasswordChangedSessionRevocationListener.class);

    private final TenantSessionRevocationHooks revocationHooks;
    private final TenantUserService userService;

    public PasswordChangedSessionRevocationListener(TenantSessionRevocationHooks revocationHooks,
                                                    TenantUserService userService) {
        this.revocationHooks = Objects.requireNonNull(revocationHooks, "revocationHooks must not be null");
        this.userService = Objects.requireNonNull(userService, "userService must not be null");
    }

    @EventListener
    public void onPasswordChanged(PasswordChangedEvent event) {
        if (event == null) {
            return;
        }
        String tenantId = event.getTenantId();
        String email = event.getEmail();
        try {
            long revoked = revocationHooks.onPasswordChanged(tenantId, email);
            // The tenant context is still bound: both password-change paths require a matching
            // tenant, so this lookup runs against the right tenant schema.
            Optional<TenantUser> user = userService.findByEmail(tenantId, email);
            if (user.isPresent() && !user.get().getUserId().equals(email)) {
                revoked += revocationHooks.onPasswordChanged(tenantId, user.get().getUserId());
            }
            if (revoked > 0) {
                log.info("Revoked {} session(s) after password change in tenant '{}'", revoked, tenantId);
            }
        } catch (RuntimeException e) {
            log.warn("Failed to revoke sessions after password change in tenant '{}'", tenantId, e);
        }
    }

}
