package com.holonplatform.multitenant.security.session;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory default {@link TenantSessionRegistry}.
 *
 * <p>Revocation is immediate for requests handled by the same JVM. In a multi-instance
 * deployment it only revokes sessions that are validated by the instance holding the map, so a
 * shared datastore-backed registry is recommended when the application runs behind a load
 * balancer.
 */
public class InMemoryTenantSessionRegistry implements TenantSessionRegistry {

    private final Map<String, TenantSession> sessions = new ConcurrentHashMap<>();
    private final Clock clock;
    private final TenantSessionPolicy policy;

    public InMemoryTenantSessionRegistry() {
        this(Clock.systemUTC(), TenantSessionPolicy.defaults());
    }

    public InMemoryTenantSessionRegistry(Clock clock, TenantSessionPolicy policy) {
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
                sessions.computeIfPresent(oldest.sessionId(),
                        (id, current) -> current.isRevoked() ? current : current.withRevoked(now));
            }
        }

        sessions.put(normalized.sessionId(), normalized);
        return normalized;
    }

    @Override
    public Optional<TenantSession> find(String sessionId) {
        if (sessionId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(sessions.get(sessionId));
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
        boolean[] touched = { false };
        sessions.computeIfPresent(sessionId, (id, current) -> {
            if (!current.isActive(at, policy.idleTimeout())) {
                return current;
            }
            touched[0] = true;
            return current.withLastAccessed(at);
        });
        return touched[0];
    }

    @Override
    public boolean revoke(String sessionId) {
        if (sessionId == null) {
            return false;
        }
        Instant now = clock.instant();
        boolean[] revoked = { false };
        sessions.computeIfPresent(sessionId, (id, current) -> {
            if (current.isRevoked()) {
                return current;
            }
            revoked[0] = true;
            return current.withRevoked(now);
        });
        return revoked[0];
    }

    @Override
    public long revokeAllForUser(String tenantId, String userId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        long count = 0;
        for (TenantSession session : sessions.values()) {
            if (session.tenantId().equals(tenantId)
                    && session.userId().equals(userId)
                    && !session.isRevoked()) {
                if (revoke(session.sessionId())) {
                    count++;
                }
            }
        }
        return count;
    }

    @Override
    public long revokeAllForTenant(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        long count = 0;
        for (TenantSession session : sessions.values()) {
            if (session.tenantId().equals(tenantId) && !session.isRevoked()) {
                if (revoke(session.sessionId())) {
                    count++;
                }
            }
        }
        return count;
    }

    @Override
    public List<TenantSession> findActiveByUser(String tenantId, String userId) {
        Instant now = clock.instant();
        List<TenantSession> result = new ArrayList<>();
        for (TenantSession session : sessions.values()) {
            if (session.tenantId().equals(tenantId)
                    && session.userId().equals(userId)
                    && session.isActive(now, policy.idleTimeout())) {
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
}
