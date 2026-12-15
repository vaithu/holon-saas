package com.holonplatform.multitenant.security.session;

import com.holonplatform.multitenant.security.session.internal.TenantSessionDatastoreHelper;
import com.holonplatform.multitenant.security.session.internal.TenantSessionEntity;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * {@link TenantSessionRegistry} backed by Holon Datastore / Hibernate, so revocations are visible
 * across all application instances sharing the tenant schema.
 */
public class DatastoreTenantSessionRegistry implements TenantSessionRegistry {

    private final TenantSessionDatastoreHelper helper;
    private final Clock clock;
    private final TenantSessionPolicy policy;

    public DatastoreTenantSessionRegistry(TenantSessionDatastoreHelper helper) {
        this(helper, Clock.systemUTC(), TenantSessionPolicy.defaults());
    }

    public DatastoreTenantSessionRegistry(TenantSessionDatastoreHelper helper, Clock clock,
                                          TenantSessionPolicy policy) {
        this.helper = Objects.requireNonNull(helper, "helper must not be null");
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.policy = policy != null ? policy : TenantSessionPolicy.defaults();
    }

    @Override
    public TenantSession register(TenantSession session) {
        Objects.requireNonNull(session, "session must not be null");
        TenantSession normalized = normalize(session);
        Instant now = clock.instant();

        if (policy.concurrencyLimitEnabled()) {
            List<TenantSession> live = new ArrayList<>(findActiveByUser(
                    normalized.tenantId(), normalized.userId()));
            live.removeIf(existing -> existing.sessionId().equals(normalized.sessionId()));
            live.sort(Comparator.comparing(TenantSession::createdAt));
            while (live.size() >= policy.maxConcurrentSessionsPerUser() && !live.isEmpty()) {
                TenantSession oldest = live.remove(0);
                revoke(oldest.sessionId());
            }
        }

        // Upsert by session id: an identity switch under the NONE fixation policy reuses the
        // same container session id, and the unique session_id index must not turn that into a
        // constraint violation.
        Optional<TenantSessionEntity> existing = helper.findBySessionId(normalized.sessionId());
        if (existing.isPresent()) {
            TenantSessionEntity entity = existing.get();
            entity.setTenantId(normalized.tenantId());
            entity.setUserId(normalized.userId());
            entity.setCreatedAt(normalized.createdAt());
            entity.setLastAccessedAt(normalized.lastAccessedAt());
            entity.setExpiresAt(normalized.expiresAt());
            entity.setRevokedAt(normalized.revokedAt());
            entity.setIpAddress(normalized.ipAddress());
            entity.setUserAgent(normalized.userAgent());
            helper.update(entity);
        } else {
            helper.insert(toEntity(normalized));
        }
        return normalized;
    }

    @Override
    public Optional<TenantSession> find(String sessionId) {
        if (sessionId == null) {
            return Optional.empty();
        }
        return helper.findBySessionId(sessionId).map(DatastoreTenantSessionRegistry::toSession);
    }

    @Override
    public boolean isActive(String sessionId) {
        return find(sessionId)
                .map(s -> s.isActive(clock.instant(), policy.idleTimeout()))
                .orElse(false);
    }

    @Override
    public boolean touch(String sessionId, Instant lastAccessedAt) {
        if (sessionId == null) {
            return false;
        }
        Instant at = lastAccessedAt != null ? lastAccessedAt : clock.instant();
        Optional<TenantSessionEntity> found = helper.findBySessionId(sessionId);
        if (found.isEmpty()) {
            return false;
        }
        TenantSessionEntity entity = found.get();
        if (!toSession(entity).isActive(at, policy.idleTimeout())) {
            return false;
        }
        entity.setLastAccessedAt(at);
        helper.update(entity);
        return true;
    }

    @Override
    public boolean revoke(String sessionId) {
        if (sessionId == null) {
            return false;
        }
        Optional<TenantSessionEntity> found = helper.findBySessionId(sessionId);
        if (found.isEmpty()) {
            return false;
        }
        TenantSessionEntity entity = found.get();
        if (entity.getRevokedAt() != null) {
            return false;
        }
        entity.setRevokedAt(clock.instant());
        helper.update(entity);
        return true;
    }

    @Override
    public long revokeAllForUser(String tenantId, String userId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        Instant now = clock.instant();
        long count = 0;
        for (TenantSessionEntity entity : helper.findByTenantAndUser(tenantId, userId)) {
            if (entity.getRevokedAt() == null) {
                entity.setRevokedAt(now);
                helper.update(entity);
                count++;
            }
        }
        return count;
    }

    @Override
    public long revokeAllForTenant(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Instant now = clock.instant();
        long count = 0;
        for (TenantSessionEntity entity : helper.findByTenant(tenantId)) {
            if (entity.getRevokedAt() == null) {
                entity.setRevokedAt(now);
                helper.update(entity);
                count++;
            }
        }
        return count;
    }

    @Override
    public List<TenantSession> findActiveByUser(String tenantId, String userId) {
        Instant now = clock.instant();
        List<TenantSession> result = new ArrayList<>();
        for (TenantSessionEntity entity : helper.findByTenantAndUser(tenantId, userId)) {
            TenantSession session = toSession(entity);
            if (session.isActive(now, policy.idleTimeout())) {
                result.add(session);
            }
        }
        return result;
    }

    @Override
    public TenantSessionPolicy getPolicy() {
        return policy;
    }

    private TenantSession normalize(TenantSession session) {
        TenantSession normalized = session;
        if (normalized.expiresAt() == null && policy.absoluteTimeoutEnabled()) {
            normalized = normalized.withExpiresAt(policy.absoluteExpiryFor(normalized.createdAt()));
        }
        return normalized;
    }

    private static TenantSessionEntity toEntity(TenantSession session) {
        TenantSessionEntity entity = new TenantSessionEntity();
        entity.setSessionId(session.sessionId());
        entity.setTenantId(session.tenantId());
        entity.setUserId(session.userId());
        entity.setCreatedAt(session.createdAt());
        entity.setLastAccessedAt(session.lastAccessedAt());
        entity.setExpiresAt(session.expiresAt());
        entity.setRevokedAt(session.revokedAt());
        entity.setIpAddress(session.ipAddress());
        entity.setUserAgent(session.userAgent());
        return entity;
    }

    private static TenantSession toSession(TenantSessionEntity entity) {
        return new TenantSession(
                entity.getSessionId(),
                entity.getTenantId(),
                entity.getUserId(),
                entity.getCreatedAt(),
                entity.getLastAccessedAt(),
                entity.getExpiresAt(),
                entity.getRevokedAt(),
                entity.getIpAddress(),
                entity.getUserAgent());
    }
}
