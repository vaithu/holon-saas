package com.holonplatform.multitenant.security.session;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Immutable record of one authenticated user session tracked by the framework.
 *
 * <p>Session revocation and expiry are represented by timestamps rather than an enum status and
 * this record is storage-agnostic: the in-memory and datastore-backed registries both convert to
 * and from it.
 *
 * @param sessionId      the container session identifier (never null)
 * @param tenantId       tenant the session belongs to (never null)
 * @param userId         authenticated principal name / user id (never null)
 * @param createdAt      when the session was registered (never null)
 * @param lastAccessedAt last activity timestamp (defaults to {@code createdAt})
 * @param expiresAt      absolute expiry, or {@code null} when no absolute cap is configured
 * @param revokedAt      when the session was revoked, or {@code null} while live
 * @param ipAddress      client IP captured at registration (nullable)
 * @param userAgent      client user agent captured at registration (nullable)
 */
public record TenantSession(String sessionId, String tenantId, String userId, Instant createdAt,
                            Instant lastAccessedAt, Instant expiresAt, Instant revokedAt,
                            String ipAddress, String userAgent) {

    public TenantSession {
        Objects.requireNonNull(sessionId, "sessionId must not be null");
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        if (lastAccessedAt == null) {
            lastAccessedAt = createdAt;
        }
    }

    /** Creates a new live session record. */
    public static TenantSession create(String sessionId, String tenantId, String userId,
                                       Instant createdAt, Instant expiresAt,
                                       String ipAddress, String userAgent) {
        return new TenantSession(sessionId, tenantId, userId, createdAt, createdAt, expiresAt,
                null, ipAddress, userAgent);
    }

    public boolean isRevoked() {
        return revokedAt != null;
    }

    /** Absolute expiry check. A null {@code expiresAt} means no absolute expiry. */
    public boolean isAbsoluteExpired(Instant now) {
        return expiresAt != null && !expiresAt.isAfter(now);
    }

    /**
     * Idle expiry check. A null, zero or negative timeout disables idle expiry. The reference
     * point is {@link #lastAccessedAt()} (falling back to {@link #createdAt()}).
     */
    public boolean isIdleExpired(Instant now, Duration idleTimeout) {
        if (idleTimeout == null || idleTimeout.isZero() || idleTimeout.isNegative()) {
            return false;
        }
        Instant reference = lastAccessedAt != null ? lastAccessedAt : createdAt;
        return !reference.plus(idleTimeout).isAfter(now);
    }

    /** Fail-closed liveness check: not revoked, not absolutely expired, not idle-expired. */
    public boolean isActive(Instant now, Duration idleTimeout) {
        return !isRevoked() && !isAbsoluteExpired(now) && !isIdleExpired(now, idleTimeout);
    }

    public TenantSession withLastAccessed(Instant at) {
        return new TenantSession(sessionId, tenantId, userId, createdAt,
                at != null ? at : lastAccessedAt, expiresAt, revokedAt, ipAddress, userAgent);
    }

    public TenantSession withRevoked(Instant at) {
        return new TenantSession(sessionId, tenantId, userId, createdAt, lastAccessedAt,
                expiresAt, at != null ? at : Instant.now(), ipAddress, userAgent);
    }

    public TenantSession withExpiresAt(Instant newExpiresAt) {
        return new TenantSession(sessionId, tenantId, userId, createdAt, lastAccessedAt,
                newExpiresAt, revokedAt, ipAddress, userAgent);
    }
}
