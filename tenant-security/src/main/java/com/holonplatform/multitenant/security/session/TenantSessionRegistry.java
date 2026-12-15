package com.holonplatform.multitenant.security.session;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * SPI for tracking and revoking tenant user sessions.
 *
 * <p>This is the cross-module revocation contract: password change, role change and tenant
 * suspension hooks call {@link #revokeAllForUser(String, String)} /
 * {@link #revokeAllForTenant(String)} so a revoked session stops working on its next request
 * (enforced by {@link TenantSessionValidationFilter}).
 *
 * <h2>Fail-closed semantics</h2>
 * <p>{@link #isActive(String)} returns {@code false} for unknown, revoked, idle-expired and
 * absolutely expired sessions alike. Callers must treat {@code false} as "refuse the request",
 * never as "not tracked".
 */
public interface TenantSessionRegistry {

    /**
     * Registers a session, applying the registry's policy (absolute expiry and concurrent
     * session limit). If the per-user limit is reached, oldest live sessions for that user are
     * revoked to make room.
     *
     * @return the stored session record
     */
    TenantSession register(TenantSession session);

    Optional<TenantSession> find(String sessionId);

    /** Returns {@code true} only if the session is known and live right now. */
    boolean isActive(String sessionId);

    /** Records activity; returns {@code true} when the session is known and was active. */
    boolean touch(String sessionId, Instant lastAccessedAt);

    /** Revokes one session; returns {@code true} only if it was live before this call. */
    boolean revoke(String sessionId);

    /** Revokes every live session for one user in one tenant; returns the number revoked. */
    long revokeAllForUser(String tenantId, String userId);

    /** Revokes every live session in a tenant; returns the number revoked. */
    long revokeAllForTenant(String tenantId);

    /** Lists live sessions for a user in a tenant. */
    List<TenantSession> findActiveByUser(String tenantId, String userId);

    /** Policy applied by this registry (used by filters to compute expiries). */
    default TenantSessionPolicy getPolicy() {
        return TenantSessionPolicy.defaults();
    }
}
