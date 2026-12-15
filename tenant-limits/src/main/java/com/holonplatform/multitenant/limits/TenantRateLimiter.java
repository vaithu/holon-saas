package com.holonplatform.multitenant.limits;

import java.time.Duration;
import java.util.Optional;

/**
 * Service for managing per-tenant rate limits.
 *
 * <h2>Algorithm</h2>
 * <p>Each tenant + key combination owns a token bucket refilled at a fixed continuous rate.
 * {@link #tryAcquire} atomically refills the bucket, then tries to consume one token; if the
 * bucket is empty it returns {@code false} (the caller decides whether to reject or wait).
 *
 * <p>Note that this is a <em>token bucket</em> (continuous refill, fractional tokens), not a
 * sliding-window counter: there is no window the requests are counted in, and the limit holds at
 * every instant rather than being averaged over a period. The Redis-backed implementation in
 * {@code tenant-cache-redis} deliberately uses a fixed-window counter instead — see its Javadoc.
 *
 * <h2>Per-instance vs shared</h2>
 * <p>The default implementation, {@code TokenBucketRateLimiter}, keeps its buckets in the local
 * JVM. With {@code N} application instances behind a load balancer, each instance allows the
 * configured rate independently, so a tenant can consume up to {@code N} times its quota. For a
 * limit that holds across instances, use the Redis-backed
 * {@code com.holonplatform.multitenant.cache.redis.ratelimit.RedisTenantRateLimiter} shipped by
 * {@code tenant-cache-redis}, which stores the counter in Redis and is registered in place of
 * this limiter by its auto-configuration.
 *
 * <h2>Unregistered keys</h2>
 * <p>{@link #attempt(String, String)} (and therefore {@link #tryAcquire} and
 * {@link #acquireOrThrow}) must <em>never</em> fail with an {@code IllegalArgumentException} on
 * the request path when a key has no registered {@link LimitDefinition}: a typo in an
 * {@code @RateLimit} key would otherwise surface as a 500 rather than as a rate-limit outcome.
 * The default implementation treats such a key as <em>denied</em> (fail closed) and logs an
 * error naming the key; applications that prefer to let unregistered keys through can set
 * {@code holon.tenant.rate-limit.deny-unknown-keys=false}, which makes the request pass and logs
 * a warning instead.
 *
 * <h2>Key naming</h2>
 * <p>Use dot-notation keys that correspond to {@link TenantLimitKeys} constants,
 * e.g. {@code "api.requests"}, {@code "email.sends"}.
 */
public interface TenantRateLimiter {

    /**
     * Attempts to acquire one permit for the given tenant and key.
     *
     * @param tenantId  the tenant; must not be null
     * @param key       the rate-limit key (e.g. {@code "api.requests"}); must not be null
     * @return {@code true} if the permit was granted; {@code false} if the limit is exceeded
     */
    boolean tryAcquire(String tenantId, String key);

    /**
     * Attempts to acquire one permit and returns the full outcome, including the remaining
     * tokens and the reset timestamp — the values needed for {@code X-RateLimit-*} and
     * {@code Retry-After} response headers.
     *
     * <p>Never throws for an unregistered key: see the class Javadoc for the deny/allow policy.
     *
     * <p>The default implementation delegates to {@link #tryAcquire} and approximates the reset
     * time with the end of the definition's window. Implementations that know better (the token
     * bucket knows exactly when the next token appears) override it.
     *
     * @param tenantId the tenant; must not be null
     * @param key      the rate-limit key; must not be null
     * @return the acquisition outcome; never null
     */
    default RateLimitResult attempt(String tenantId, String key) {
        Optional<LimitDefinition> maybeDefinition = findDefinition(key);
        if (maybeDefinition.isEmpty()) {
            // The implementation-specific deny/allow policy is not reachable from this default
            // method; fail closed rather than throwing on the request path.
            return RateLimitResult.denied(System.currentTimeMillis());
        }
        LimitDefinition def = maybeDefinition.get();
        boolean allowed = tryAcquire(tenantId, key);
        long remaining = remaining(tenantId, key);
        long resetAt = System.currentTimeMillis() + def.window().toMillis();
        return allowed
                ? RateLimitResult.allowed(remaining, resetAt)
                : RateLimitResult.denied(resetAt);
    }

    /**
     * Acquires one permit or throws {@link RateLimitExceededException}.
     *
     * <p>The exception carries the {@link RateLimitResult} from {@link #attempt}, so an HTTP
     * layer can emit the {@code Retry-After} header without re-querying the limiter.
     *
     * @param tenantId  the tenant; must not be null
     * @param key       the rate-limit key; must not be null
     * @throws RateLimitExceededException if the limit is exceeded
     */
    default void acquireOrThrow(String tenantId, String key) {
        RateLimitResult result = attempt(tenantId, key);
        if (result.allowed()) {
            return;
        }
        Optional<LimitDefinition> def = findDefinition(key);
        if (def.isPresent()) {
            throw new RateLimitExceededException(tenantId, key,
                    def.get().maxRequests(), def.get().window().toSeconds(), result);
        }
        // An unregistered key can be denied (default) or allowed by the implementation's
        // policy. If it was denied, surface that as a rate-limit outcome, never as an
        // IllegalArgumentException / HTTP 500.
        throw new RateLimitExceededException(tenantId, key, 0L, 0L, result,
                "Rate limit exceeded for tenant '" + tenantId + "' on '" + key
                        + "': no LimitDefinition is registered for this key");
    }

    /**
     * Attempts to acquire one permit inside a subject-scoped bucket ({@link RateLimitScope#USER}
     * or {@link RateLimitScope#IP}) and returns the full outcome.
     *
     * <p>The bucket is the one for {@code (tenantId, baseKey, subject)}: the scope and subject are
     * encoded into the key by {@link ScopedRateLimitKeys}, which is why both shipped
     * implementations resolve a {@link LimitDefinition} through the base key. An application
     * registers the limit once on the base key and gets one bucket per user/IP for free.
     *
     * <p>An unresolvable or blank subject is charged to the tenant bucket (the key is composed
     * unchanged), never to an unlimited or shared-unknown bucket — see {@link RateLimitScope}.
     *
     * @param tenantId the tenant; must not be null
     * @param key      the configured rate-limit key (the base key); must not be null
     * @param scope    the scope; null or {@link RateLimitScope#TENANT} means the tenant bucket
     * @param subject  the user id or client IP; may be null/blank (falls back to the tenant)
     * @return the acquisition outcome; never null
     */
    default RateLimitResult attempt(String tenantId, String key, RateLimitScope scope, String subject) {
        return attempt(tenantId, ScopedRateLimitKeys.compose(key, scope, subject));
    }

    /**
     * Acquires one permit inside a subject-scoped bucket or throws
     * {@link RateLimitExceededException}. The exception's {@code limitKey} is the scoped key
     * (e.g. {@code api.requests#user:alice}) so the offending subject shows up in logs and in
     * the {@code 429} body, while the {@link LimitDefinition} is still the base key's.
     *
     * @param tenantId the tenant; must not be null
     * @param key      the configured rate-limit key (the base key); must not be null
     * @param scope    the scope; null or {@link RateLimitScope#TENANT} means the tenant bucket
     * @param subject  the user id or client IP; may be null/blank (falls back to the tenant)
     * @throws RateLimitExceededException if the limit is exceeded
     */
    default void acquireOrThrow(String tenantId, String key, RateLimitScope scope, String subject) {
        String scopedKey = ScopedRateLimitKeys.compose(key, scope, subject);
        RateLimitResult result = attempt(tenantId, scopedKey);
        if (result.allowed()) {
            return;
        }
        // Look the definition up on the base key: that is where applications register it.
        Optional<LimitDefinition> def = findDefinition(ScopedRateLimitKeys.baseKey(scopedKey));
        if (def.isPresent()) {
            throw new RateLimitExceededException(tenantId, scopedKey,
                    def.get().maxRequests(), def.get().window().toSeconds(), result);
        }
        throw new RateLimitExceededException(tenantId, scopedKey, 0L, 0L, result,
                "Rate limit exceeded for tenant '" + tenantId + "' on '" + scopedKey
                        + "': no LimitDefinition is registered for key '"
                        + ScopedRateLimitKeys.baseKey(scopedKey) + "'");
    }

    /**
     * Returns the {@link LimitDefinition} configured for the given key.
     *
     * <p>This is a configuration lookup, not a request-path operation: it throws
     * {@link IllegalArgumentException} for an unregistered key. Use {@link #attempt} (or
     * {@link #tryAcquire}) on the request path, which applies the deny/allow policy described in
     * the class Javadoc instead.
     *
     * @param key the rate-limit key; must not be null
     * @return the limit definition; never null
     */
    LimitDefinition getDefinition(String key);

    /**
     * Looks up the {@link LimitDefinition} for a key without throwing.
     *
     * <p>Request-path code that wants to know the configured limit (for example to populate
     * {@code X-RateLimit-Limit} headers, or to build an exception) should use this method
     * instead of {@link #getDefinition(String)}, so that an unregistered key cannot turn into an
     * {@code IllegalArgumentException} deep inside the request.
     *
     * @param key the rate-limit key; must not be null
     * @return the definition, or {@link Optional#empty()} when the key is not registered
     */
    default Optional<LimitDefinition> findDefinition(String key) {
        try {
            return Optional.ofNullable(getDefinition(key));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /**
     * Registers (or replaces) the limit definition for a key.
     *
     * <p>An application that defines its own limit keys — as opposed to the
     * {@link TenantLimitKeys} defaults the auto-configurations register — has to call this at
     * start-up, otherwise {@link #tryAcquire} has no bucket to consult for that key.
     *
     * <p>This is declared here, rather than only on the individual implementations, so that
     * callers do not have to know which implementation they were given. Before it existed,
     * application code had to write {@code if (limiter instanceof TokenBucketRateLimiter b)}
     * to register anything, which meant that merely putting Redis on the classpath — and so
     * swapping in a different implementation — made those registrations silently disappear and
     * left the corresponding limits unenforced.
     *
     * <p>The default implementation throws, so that an implementation which genuinely cannot
     * accept definitions at runtime (a fixed-configuration or remote-policy limiter) fails
     * loudly instead of quietly ignoring the call.
     *
     * @param key        the rate-limit key; must not be null
     * @param definition the definition to apply; must not be null
     * @throws UnsupportedOperationException if this implementation does not support runtime
     *         registration
     */
    default void registerDefinition(String key, LimitDefinition definition) {
        throw new UnsupportedOperationException(getClass().getName()
                + " does not support registering limit definitions at runtime");
    }

    /**
     * Registers (or replaces) several limit definitions at once.
     *
     * @param definitions definitions by key; must not be null
     * @throws UnsupportedOperationException if this implementation does not support runtime
     *         registration
     */
    default void registerDefinitions(java.util.Map<String, LimitDefinition> definitions) {
        definitions.forEach(this::registerDefinition);
    }

    /**
     * Resets the bucket for the given tenant and key.
     * Useful after a plan upgrade.
     *
     * @param tenantId the tenant; must not be null
     * @param key      the rate-limit key; must not be null
     */
    void reset(String tenantId, String key);

    /**
     * Returns the number of remaining permits in the current window.
     *
     * @param tenantId the tenant; must not be null
     * @param key      the rate-limit key; must not be null
     * @return remaining permits (0 = bucket empty)
     */
    long remaining(String tenantId, String key);

    // ── Nested type ───────────────────────────────────────────────────────────

    /**
     * Immutable definition of a rate-limit bucket.
     *
     * @param maxRequests maximum number of requests allowed in the window
     * @param window      refill period (e.g. {@link Duration#ofMinutes(1)})
     */
    record LimitDefinition(long maxRequests, Duration window) {

        public static LimitDefinition of(long maxRequests, Duration window) {
            return new LimitDefinition(maxRequests, window);
        }

        /** Shorthand: N requests per minute. */
        public static LimitDefinition perMinute(long n) {
            return of(n, Duration.ofMinutes(1));
        }

        /** Shorthand: N requests per second. */
        public static LimitDefinition perSecond(long n) {
            return of(n, Duration.ofSeconds(1));
        }

        /** Shorthand: N requests per hour. */
        public static LimitDefinition perHour(long n) {
            return of(n, Duration.ofHours(1));
        }
    }
}
