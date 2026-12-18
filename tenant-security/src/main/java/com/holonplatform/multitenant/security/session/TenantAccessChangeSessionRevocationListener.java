package com.holonplatform.multitenant.security.session;

import com.holonplatform.multitenant.permissions.audit.TenantAccessChangeEvent;
import org.springframework.context.event.EventListener;

import java.util.Objects;

/**
 * Revokes live sessions when tenant membership changes make the current sessions stale.
 *
 * <p>{@code tenant-users} publishes {@link TenantAccessChangeEvent} for profile/membership
 * changes, but it cannot call {@link TenantSessionRevocationHooks} directly: the users module
 * does not depend on tenant-security. Listening to the event keeps the dependency one-way
 * (tenant-security knows the permissions event contract; tenant-users does not know security)
 * while still immediately invalidating sessions for suspended, removed or re-roled users.
 *
 * <p>Event types that do not affect a user's live access (permission grants at role level, role
 * creation, user activation, ...) are ignored: sessions are only revoked when the user's own
 * membership or role changed.
 *
 * <p>Revocation failures propagate to the publisher (fail-closed): silently swallowing them
 * would leave a suspended user's sessions alive after the change reported success.
 */
public class TenantAccessChangeSessionRevocationListener {

    private final TenantSessionRevocationHooks revocationHooks;

    public TenantAccessChangeSessionRevocationListener(TenantSessionRevocationHooks revocationHooks) {
        this.revocationHooks = Objects.requireNonNull(revocationHooks,
                "revocationHooks must not be null");
    }

    /**
     * Translates a user-scoped access change into the matching revocation hook.
     */
    @EventListener
    public void onTenantAccessChanged(TenantAccessChangeEvent event) {
        if (event == null || event.getType() == null) {
            return;
        }
        String subject = event.getSubject();
        if (subject == null || subject.isBlank()) {
            // Subject is the user identifier for these event types; without one there is no
            // specific user to revoke, and revoking the whole tenant would be an over-reaction.
            return;
        }
        switch (event.getType()) {
            case USER_SUSPENDED, USER_REMOVED ->
                    revocationHooks.onUserSuspended(event.getTenantId(), subject);
            case USER_ROLE_CHANGED ->
                    revocationHooks.onUserRoleChanged(event.getTenantId(), subject);
            default -> {
                // Not a per-user membership/role change: sessions remain valid.
            }
        }
    }
}
