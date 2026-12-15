package com.holonplatform.multitenant.limits.internal;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.holonplatform.multitenant.limits.RateLimitResult;
import com.holonplatform.multitenant.limits.ScopedRateLimitKeys;
import com.holonplatform.multitenant.limits.TenantRateLimiter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe in-memory {@link TenantRateLimiter} backed by per-(tenant, key) token buckets.
 *
 * <h2>Algorithm</h2>
 * <p>Each bucket uses a continuous <em>token-bucket</em> model:
 * <ul>
 *   <li>Capacity = {@code LimitDefinition.maxRequests()}</li>
 *   <li>Tokens are added at a rate of {@code capacity / windowNanos} tokens per nanosecond.</li>
 *   <li>Each {@link #tryAcquire} call atomically refills then tries to consume one token.</li>
 *   <li>Partial tokens are accumulated; the floor is taken before consumption.</li>
 * </ul>
 * This is <em>not</em> a sliding-window counter: there is no window the requests are counted in,
 * and the limit holds at every instant. The Redis-backed implementation in
 * {@code tenant-cache-redis} is a fixed-window counter instead.
 *
 * <h2>Per-instance state</h2>
 * <p>The buckets live in this JVM. With several application instances behind a load balancer
 * each instance enforces the configured rate independently, so the effective cluster-wide rate is
 * up to {@code instances * limit}. Deploy the Redis-backed limiter from {@code tenant-cache-redis}
 * when the limit has to hold across instances; this class is the correct choice for a single
 * instance or for coarse protection of local resources.
 *
 * <h2>Unknown keys</h2>
 * <p>The request path ({@link #tryAcquire}, {@link #attempt}) never throws for a key without a
 * registered {@link LimitDefinition}: a typo in an {@code @RateLimit} key would otherwise surface
 * as an HTTP 500. By default such a request is <em>denied</em> (fail closed) and an error naming
 * the key is logged once per key; construct this limiter with {@code denyUnknownKeys = false}
 * (property {@code holon.tenant.rate-limit.deny-unknown-keys=false}) to let unregistered keys
 * through with a warning instead. {@link #getDefinition(String)} remains a configuration lookup
 * and still throws {@link IllegalArgumentException}.
 *
 * <h2>Thread safety</h2>
 * <p>The bucket store is a Caffeine {@link com.github.benmanes.caffeine.cache.Cache}.
 * Each {@code TokenBucket} instance is guarded internally with {@code synchronized}
 * to keep the refill + consume operation atomic without external locking.
 *
 * <h2>Memory bound</h2>
 * <p>Buckets are evicted after a period of inactivity (default 1 hour) and the total
 * number of tracked buckets is capped (default 100,000), so long-lived JVMs with many
 * tenants/keys don't accumulate memory unboundedly. This is safe because an idle-evicted
 * bucket is semantically equivalent to "not yet seen" — {@link #remaining} already treats
 * a missing bucket as full capacity, and a bucket idle longer than its window would have
 * refilled to full capacity anyway.
 */
public class TokenBucketRateLimiter implements TenantRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(TokenBucketRateLimiter.class);

    /** Default idle-eviction period for buckets with no recent activity. */
    public static final Duration DEFAULT_IDLE_EVICTION = Duration.ofHours(1);

    /** Default hard cap on the total number of tracked buckets across all tenants/keys. */
    public static final long DEFAULT_MAX_BUCKETS = 100_000;

    /** Default value of the unregistered-key policy: {@code true} = deny (fail closed). */
    public static final boolean DEFAULT_DENY_UNKNOWN_KEYS = true;

    /** key → limit definition */
    private final ConcurrentHashMap<String, LimitDefinition> definitions = new ConcurrentHashMap<>();

    /** Unknown keys already reported at ERROR level, so a misconfigured key cannot flood the log. */
    private final Set<String> reportedUnknownKeys = ConcurrentHashMap.newKeySet();

    /** (tenantId + "\0" + key) → bucket, evicted after inactivity and capped in size. */
    private final com.github.benmanes.caffeine.cache.Cache<String, TokenBucket> buckets;

    /** Whether a request for an unregistered key is denied ({@code true}) or allowed. */
    private final boolean denyUnknownKeys;

    /**
     * Creates a rate limiter with the default idle-eviction period ({@link #DEFAULT_IDLE_EVICTION}),
     * bucket cap ({@link #DEFAULT_MAX_BUCKETS}) and the default unknown-key policy
     * ({@link #DEFAULT_DENY_UNKNOWN_KEYS}, i.e. deny).
     */
    public TokenBucketRateLimiter() {
        this(DEFAULT_IDLE_EVICTION, DEFAULT_MAX_BUCKETS, DEFAULT_DENY_UNKNOWN_KEYS);
    }

    /**
     * Creates a rate limiter with a custom idle-eviction period and bucket cap, keeping the
     * default unknown-key policy ({@link #DEFAULT_DENY_UNKNOWN_KEYS}).
     *
     * @param idleEviction how long a bucket may go untouched before it is evicted; must not be null
     * @param maxBuckets   hard cap on the total number of tracked buckets across all tenants/keys
     */
    public TokenBucketRateLimiter(Duration idleEviction, long maxBuckets) {
        this(idleEviction, maxBuckets, DEFAULT_DENY_UNKNOWN_KEYS);
    }

    /**
     * Creates a rate limiter with a custom idle-eviction period, bucket cap and unknown-key
     * policy.
     *
     * @param idleEviction   how long a bucket may go untouched before it is evicted; must not be null
     * @param maxBuckets     hard cap on the total number of tracked buckets across all tenants/keys
     * @param denyUnknownKeys {@code true} to deny requests whose key has no registered
     *                       {@link LimitDefinition} (fail closed), {@code false} to allow them
     */
    public TokenBucketRateLimiter(Duration idleEviction, long maxBuckets, boolean denyUnknownKeys) {
        Objects.requireNonNull(idleEviction, "idleEviction must not be null");
        this.denyUnknownKeys = denyUnknownKeys;
        this.buckets = Caffeine.newBuilder()
                .expireAfterAccess(idleEviction)
                .maximumSize(maxBuckets)
                .build();
    }

    /**
     * Whether requests for an unregistered key are denied by this limiter.
     */
    public boolean isDenyUnknownKeys() {
        return denyUnknownKeys;
    }

    // ── Configuration ─────────────────────────────────────────────────────────

    /**
     * Registers (or replaces) the limit definition for the given key.
     *
     * @param key        rate-limit key; must not be null
     * @param definition bucket capacity and window; must not be null
     */
    @Override
    public void registerDefinition(String key, LimitDefinition definition) {
        Objects.requireNonNull(key,        "key must not be null");
        Objects.requireNonNull(definition, "definition must not be null");
        definitions.put(key, definition);
        reportedUnknownKeys.remove(key);
    }

    /**
     * Bulk-registers definitions from a map (e.g. loaded from config).
     *
     * @param defs map of key → definition; must not be null
     */
    @Override
    public void registerDefinitions(Map<String, LimitDefinition> defs) {
        Objects.requireNonNull(defs, "defs must not be null");
        defs.forEach(this::registerDefinition);
    }

    // ── TenantRateLimiter ─────────────────────────────────────────────────────

    @Override
    public boolean tryAcquire(String tenantId, String key) {
        return attempt(tenantId, key).allowed();
    }

    @Override
    public RateLimitResult attempt(String tenantId, String key) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(key,      "key must not be null");

        LimitDefinition def = lookupDefinition(key);
        if (def == null) {
            return unknownKeyOutcome(tenantId, key);
        }

        TokenBucket bucket = buckets.get(bucketId(tenantId, key),
                id -> new TokenBucket(def.maxRequests(), def.window().toNanos()));
        RateLimitResult result = bucket.tryConsumeWithResult();
        if (!result.allowed()) {
            log.debug("Rate limit exceeded for tenant='{}' key='{}'", tenantId, key);
        }
        return result;
    }

    @Override
    public LimitDefinition getDefinition(String key) {
        Objects.requireNonNull(key, "key must not be null");
        return requireDefinition(key);
    }

    @Override
    public void reset(String tenantId, String key) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(key,      "key must not be null");
        buckets.invalidate(bucketId(tenantId, key));
        log.debug("Reset bucket for tenant='{}' key='{}'", tenantId, key);
    }

    @Override
    public long remaining(String tenantId, String key) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(key,      "key must not be null");
        LimitDefinition def = lookupDefinition(key);
        if (def == null) {
            // Consistent with the request-path policy: a denied key has nothing left, an
            // allowed one is unbounded. Never throw for an unregistered key.
            return denyUnknownKeys ? 0L : Long.MAX_VALUE;
        }
        TokenBucket bucket = buckets.getIfPresent(bucketId(tenantId, key));
        if (bucket == null) {
            return def.maxRequests(); // untouched (or evicted-while-idle) bucket is full
        }
        return bucket.getTokens();
    }

    /**
     * Returns the current number of tracked buckets across all tenants/keys — useful for
     * monitoring the memory footprint of this limiter.
     */
    public long trackedBucketCount() {
        return buckets.estimatedSize();
    }

    /**
     * Forces pending Caffeine maintenance (size-based and idle-based eviction) to run
     * synchronously. Caffeine normally performs this lazily during reads/writes, so this is
     * mainly useful for tests and diagnostics that need deterministic, immediate eviction.
     */
    public void cleanUp() {
        buckets.cleanUp();
    }

    // ── Internals ─────────────────────────────────────────────────────────────

    private RateLimitResult unknownKeyOutcome(String tenantId, String key) {
        if (denyUnknownKeys) {
            if (reportedUnknownKeys.add(key)) {
                log.error("No LimitDefinition registered for rate-limit key '{}' (tenant='{}'): "
                        + "denying the request. Register the definition (registerDefinition) or set "
                        + "holon.tenant.rate-limit.deny-unknown-keys=false to allow unregistered keys.",
                        key, tenantId);
            } else {
                log.debug("Denied request for unregistered rate-limit key '{}' (tenant='{}')",
                        key, tenantId);
            }
            return RateLimitResult.denied(System.currentTimeMillis());
        }
        log.warn("No LimitDefinition registered for rate-limit key '{}' (tenant='{}'): allowing the "
                + "request because holon.tenant.rate-limit.deny-unknown-keys=false", key, tenantId);
        return RateLimitResult.unlimited(System.currentTimeMillis());
    }

    private LimitDefinition requireDefinition(String key) {
        LimitDefinition def = lookupDefinition(key);
        if (def == null) {
            throw new IllegalArgumentException(
                    "No LimitDefinition registered for key '" + ScopedRateLimitKeys.baseKey(key) + "'. "
                    + "Call registerDefinition() or use TenantRateLimitAutoConfiguration.");
        }
        return def;
    }

    /**
     * Resolves the definition for a request key. Per-user / per-IP buckets are addressed with a
     * scoped key ({@code api.requests#user:alice}, see {@link ScopedRateLimitKeys}) while the
     * definition is registered once on the base key, so the suffix is stripped when the exact
     * key has no definition of its own — that also keeps an explicitly registered scoped
     * definition working.
     */
    private LimitDefinition lookupDefinition(String key) {
        LimitDefinition def = definitions.get(key);
        if (def != null) {
            return def;
        }
        String baseKey = ScopedRateLimitKeys.baseKey(key);
        return baseKey.equals(key) ? null : definitions.get(baseKey);
    }

    private static String bucketId(String tenantId, String key) {
        return tenantId + '\u0000' + key;
    }

    // ── TokenBucket ───────────────────────────────────────────────────────────

    /**
     * Continuous token-bucket implementation.
     *
     * <p>Tokens are accumulated as a {@code double} so that sub-token refill
     * rates work correctly for small windows (e.g. 1 req/s). The consumption
     * step takes the floor before decrementing.
     */
    static final class TokenBucket {

        private final double capacity;
        private final double tokensPerNano;

        private double tokens;
        private long   lastRefillNanos;

        TokenBucket(long capacity, long windowNanos) {
            this.capacity        = capacity;
            this.tokensPerNano   = windowNanos > 0L ? (double) capacity / windowNanos : 0d;
            this.tokens          = capacity;
            this.lastRefillNanos = System.nanoTime();
        }

        /**
         * Atomically refills and consumes one token, returning the outcome together with the
         * timestamps a caller needs for {@code Retry-After} / {@code X-RateLimit-*} headers.
         *
         * <p>For an allowed request {@code resetAtEpochMs} is when the bucket is back at full
         * capacity; for a denied request it is when the next whole token becomes available
         * (the earliest moment a retry can succeed), which for a token bucket is well defined
         * even though there is no window to "reset".
         */
        synchronized RateLimitResult tryConsumeWithResult() {
            refill();
            if (tokens >= 1.0) {
                tokens -= 1.0;
                return RateLimitResult.allowed((long) tokens, resetAt(millisUntil(capacity - tokens)));
            }
            return RateLimitResult.denied(resetAt(millisUntil(1.0 - tokens)));
        }

        synchronized long getTokens() {
            refill();
            return (long) tokens;
        }

        private void refill() {
            long now     = System.nanoTime();
            long elapsed = now - lastRefillNanos;
            if (elapsed > 0) {
                tokens = Math.min(capacity, tokens + elapsed * tokensPerNano);
                lastRefillNanos = now;
            }
        }

        /**
         * Milliseconds needed to accumulate {@code missingTokens}; {@link Long#MAX_VALUE} when
         * the bucket can never refill (non-positive window or capacity).
         */
        private long millisUntil(double missingTokens) {
            if (missingTokens <= 0d) {
                return 0L;
            }
            if (tokensPerNano <= 0d) {
                return Long.MAX_VALUE;
            }
            double millis = missingTokens / tokensPerNano / 1_000_000d;
            if (Double.isNaN(millis) || Double.isInfinite(millis) || millis >= (double) Long.MAX_VALUE) {
                return Long.MAX_VALUE;
            }
            return (long) Math.ceil(millis);
        }

        private static long resetAt(long delayMs) {
            long now = System.currentTimeMillis();
            if (delayMs >= Long.MAX_VALUE - now) {
                return Long.MAX_VALUE;
            }
            return now + delayMs;
        }
    }
}
