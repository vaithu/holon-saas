package com.holonplatform.multitenant.security.session;

import java.time.Duration;
import java.time.Instant;

/**
 * Session lifetime and concurrency policy applied by {@link TenantSessionRegistry}
 * implementations.
 *
 * <p>A {@code null}, zero or negative idle/absolute timeout disables that timeout. A
 * {@code maxConcurrentSessionsPerUser} of zero or less disables the concurrency cap.
 *
 * @param idleTimeout                     maximum inactivity before a session expires
 * @param absoluteTimeout                 maximum total lifetime, regardless of activity
 * @param maxConcurrentSessionsPerUser    maximum live sessions per user (oldest are revoked)
 */
public record TenantSessionPolicy(Duration idleTimeout, Duration absoluteTimeout,
                                  int maxConcurrentSessionsPerUser) {

    public static final Duration DEFAULT_IDLE_TIMEOUT = Duration.ofMinutes(30);
    public static final Duration DEFAULT_ABSOLUTE_TIMEOUT = Duration.ofHours(12);
    public static final int DEFAULT_MAX_CONCURRENT_SESSIONS_PER_USER = 5;

    public TenantSessionPolicy {
        if (maxConcurrentSessionsPerUser < 0) {
            maxConcurrentSessionsPerUser = 0;
        }
    }

    public static TenantSessionPolicy defaults() {
        return new TenantSessionPolicy(DEFAULT_IDLE_TIMEOUT, DEFAULT_ABSOLUTE_TIMEOUT,
                DEFAULT_MAX_CONCURRENT_SESSIONS_PER_USER);
    }

    public boolean idleTimeoutEnabled() {
        return idleTimeout != null && !idleTimeout.isZero() && !idleTimeout.isNegative();
    }

    public boolean absoluteTimeoutEnabled() {
        return absoluteTimeout != null && !absoluteTimeout.isZero() && !absoluteTimeout.isNegative();
    }

    public boolean concurrencyLimitEnabled() {
        return maxConcurrentSessionsPerUser > 0;
    }

    /** Computes the absolute expiry for a session created at {@code createdAt}, or null. */
    public Instant absoluteExpiryFor(Instant createdAt) {
        return absoluteTimeoutEnabled() ? createdAt.plus(absoluteTimeout) : null;
    }
}
