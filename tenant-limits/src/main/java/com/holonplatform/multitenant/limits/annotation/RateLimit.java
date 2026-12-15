package com.holonplatform.multitenant.limits.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a method as subject to tenant-scoped rate limiting.
 *
 * <p>When Spring AOP is present, the {@code RateLimitAspect} intercepts
 * every call to an annotated method and invokes
 * {@link com.holonplatform.multitenant.limits.TenantRateLimiter#acquireOrThrow}
 * before the method body executes. The tenant ID is resolved from
 * {@link com.holonplatform.multitenant.TenantContext#peekTenantId()}.
 *
 * <h2>Usage</h2>
 * <pre>{@code
 * @RateLimit(key = TenantLimitKeys.API_REQUESTS)
 * public ResponseDto callApi(RequestDto request) { ... }
 * }</pre>
 *
 * <p>If no tenant is active the guard is skipped (system/admin calls are
 * never rate-limited by default): the buckets are keyed by tenant, so there is nothing to
 * charge outside a tenant context.
 *
 * <p>A {@link #key()} with no registered
 * {@link com.holonplatform.multitenant.limits.TenantRateLimiter.LimitDefinition} does not
 * surface as an {@code IllegalArgumentException}/{@code 500}: the limiter's unknown-key policy
 * applies (denied by default, i.e. the same
 * {@link com.holonplatform.multitenant.limits.RateLimitExceededException} a quota exhaustion
 * produces), and can be relaxed with
 * {@code holon.tenant.rate-limit.deny-unknown-keys=false}.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RateLimit {

    /**
     * The rate-limit key that identifies which bucket to consume from.
     * Should be one of the constants in
     * {@link com.holonplatform.multitenant.limits.TenantLimitKeys}.
     */
    String key();

    /**
     * What the limit is charged against inside the tenant: the tenant as a whole (default), the
     * authenticated user, or the client IP address.
     *
     * <p>The {@link #key()} is still the configured key; the subject is encoded into a scoped key
     * by {@link com.holonplatform.multitenant.limits.ScopedRateLimitKeys}, so no extra limit
     * definition has to be registered per user or per IP.
     *
     * <p>When the subject cannot be resolved (no authenticated user, no servlet request bound to
     * the thread), the call is charged to the tenant bucket instead — a missing subject never
     * becomes a bypass. Resolve subjects with a
     * {@link com.holonplatform.multitenant.limits.RateLimitSubjectResolver} bean; the default one
     * reads Spring Security's {@code SecurityContextHolder} and the servlet request reflectively.
     */
    com.holonplatform.multitenant.limits.RateLimitScope scope()
            default com.holonplatform.multitenant.limits.RateLimitScope.TENANT;
}

