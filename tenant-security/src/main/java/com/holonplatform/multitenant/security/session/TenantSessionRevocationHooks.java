package com.holonplatform.multitenant.security.session;

import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.event.TenantStatusChangedEvent;
import com.holonplatform.multitenant.security.audit.CurrentActor;
import com.holonplatform.multitenant.security.audit.IdentityAuditAction;
import com.holonplatform.multitenant.security.audit.IdentityAuditPublisher;
import org.springframework.context.event.EventListener;

import java.util.Objects;

/**
 * Hooks that revoke sessions when identity state changes: password change, role change, user
 * suspension and tenant suspension.
 *
 * <p>Password/role changes are owned by other modules (A1's credential store and the tenant-users
 * module); this class is the single call site they should use so that session revocation is
 * always paired with an identity audit entry. Tenant suspension is wired automatically via
 * {@link #onTenantStatusChanged(TenantStatusChangedEvent)} when this bean is registered.
 */
public class TenantSessionRevocationHooks {

    private final TenantSessionRegistry registry;
    private final IdentityAuditPublisher auditPublisher;

    public TenantSessionRevocationHooks(TenantSessionRegistry registry,
                                        IdentityAuditPublisher auditPublisher) {
        this.registry = Objects.requireNonNull(registry, "registry must not be null");
        this.auditPublisher = auditPublisher;
    }

    /** Revokes every session for a user after a password change. */
    public long onPasswordChanged(String tenantId, String userId) {
        return revokeForUser(tenantId, userId, IdentityAuditAction.SESSION_REVOKED_FOR_USER,
                "Revoked all sessions after password change");
    }

    /** Revokes every session for a user after a role change so new permissions apply on re-login. */
    public long onUserRoleChanged(String tenantId, String userId) {
        return revokeForUser(tenantId, userId, IdentityAuditAction.SESSION_REVOKED_FOR_USER,
                "Revoked all sessions after role change");
    }

    /** Revokes every session for a suspended or removed user. */
    public long onUserSuspended(String tenantId, String userId) {
        return revokeForUser(tenantId, userId, IdentityAuditAction.SESSION_REVOKED_FOR_USER,
                "Revoked all sessions for suspended user");
    }

    /** Revokes every session in a suspended/deleted tenant. */
    public long onTenantSuspended(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        long revoked = registry.revokeAllForTenant(tenantId);
        if (revoked > 0 && auditPublisher != null) {
            auditPublisher.publish(tenantId, IdentityAuditAction.SESSION_REVOKED_FOR_TENANT,
                    CurrentActor.name(), "Tenant", tenantId,
                    "Revoked " + revoked + " session(s) for tenant " + tenantId);
        }
        return revoked;
    }

    /** Revokes one specific session (logout / administrative force-logout). */
    public boolean revokeSession(String tenantId, String sessionId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(sessionId, "sessionId must not be null");
        boolean revoked = registry.revoke(sessionId);
        if (revoked && auditPublisher != null) {
            auditPublisher.publish(tenantId, IdentityAuditAction.SESSION_REVOKED,
                    CurrentActor.name(), "Session", sessionId,
                    "Revoked session " + sessionId);
        }
        return revoked;
    }

    /**
     * Automatic hook: any transition away from {@link TenantStatus#ACTIVE} revokes every session
     * in that tenant.
     */
    @EventListener
    public void onTenantStatusChanged(TenantStatusChangedEvent event) {
        if (event != null && event.getNewStatus() != null
                && event.getNewStatus() != TenantStatus.ACTIVE) {
            onTenantSuspended(event.getTenantId());
        }
    }

    private long revokeForUser(String tenantId, String userId, IdentityAuditAction action,
                               String description) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        long revoked = registry.revokeAllForUser(tenantId, userId);
        if (revoked > 0 && auditPublisher != null) {
            auditPublisher.publish(tenantId, action, CurrentActor.name(), "User", userId,
                    description + " for user " + userId);
        }
        return revoked;
    }
}
