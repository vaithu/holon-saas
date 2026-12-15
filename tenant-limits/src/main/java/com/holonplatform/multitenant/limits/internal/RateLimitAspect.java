package com.holonplatform.multitenant.limits.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.limits.RateLimitScope;
import com.holonplatform.multitenant.limits.RateLimitSubjectResolver;
import com.holonplatform.multitenant.limits.TenantRateLimiter;
import com.holonplatform.multitenant.limits.annotation.RateLimit;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;

/**
 * AOP aspect that enforces {@link RateLimit} on annotated methods.
 *
 * <h2>Resolution order</h2>
 * <ol>
 *   <li>Peeks the current tenant via {@link TenantContext#peekTenantId()}.</li>
 *   <li>If no tenant is active the call is allowed through, <em>without</em> consulting the
 *       limiter: the buckets are keyed by tenant, so there is no bucket to charge for a
 *       system / platform-scope call (for example a scheduled job or an admin operation that
 *       runs outside any tenant context). This is a deliberate, documented bypass — it is not
 *       a licensing or quota decision, and only tenant-scoped calls consume a tenant's rate
 *       budget.</li>
 *   <li>Delegates to {@link TenantRateLimiter#acquireOrThrow(String, String)}.</li>
 * </ol>
 *
 * <h2>Failure behaviour</h2>
 * <p>An exhausted bucket surfaces as {@link com.holonplatform.multitenant.limits.RateLimitExceededException},
 * which carries the {@code RateLimitResult} (remaining tokens, reset timestamp, retry-after) so
 * an HTTP layer can emit {@code 429} with {@code Retry-After} /
 * {@code X-RateLimit-Remaining} / {@code X-RateLimit-Reset} headers.
 *
 * <p>An {@link RateLimit#key()} with no registered limit definition is <em>not</em> turned into an
 * {@link IllegalArgumentException}: the limiter applies its documented unknown-key policy instead
 * (denied by default, producing the same {@code 429}-class exception a quota exhaustion does).
 *
 * <p>The aspect is registered only when {@code org.aspectj.lang.annotation.Aspect}
 * is on the classpath; it is therefore safe to include the module as an optional
 * dependency.
 */
@Aspect
@Order(10)
public class RateLimitAspect {

    private static final Logger log = LoggerFactory.getLogger(RateLimitAspect.class);

    private final TenantRateLimiter rateLimiter;
    /** Null when no resolver bean exists: scoped annotations then charge the tenant bucket. */
    private final RateLimitSubjectResolver subjectResolver;

    public RateLimitAspect(TenantRateLimiter rateLimiter) {
        this(rateLimiter, null);
    }

    public RateLimitAspect(TenantRateLimiter rateLimiter, RateLimitSubjectResolver subjectResolver) {
        this.rateLimiter = rateLimiter;
        this.subjectResolver = subjectResolver;
    }

    @Around("@annotation(rateLimit)")
    public Object enforce(ProceedingJoinPoint pjp, RateLimit rateLimit) throws Throwable {
        String tenantId = TenantContext.peekTenantId();
        if (tenantId == null) {
            // No tenant → system call; nothing to charge, so bypass rate limiting.
            log.trace("@RateLimit bypassed (no tenant context) on {}", pjp.getSignature().toShortString());
            return pjp.proceed();
        }
        String key = rateLimit.key();
        RateLimitScope scope = rateLimit.scope();
        if (scope == null || scope == RateLimitScope.TENANT) {
            log.trace("@RateLimit check tenant='{}' key='{}'", tenantId, key);
            rateLimiter.acquireOrThrow(tenantId, key);
            return pjp.proceed();
        }
        String subject = resolveSubject(scope, tenantId, key, pjp);
        if (subject == null) {
            // No subject to charge (no authenticated user / no bound request): fall back to the
            // tenant bucket. Skipping the check would turn a missing subject into a bypass.
            log.debug("@RateLimit(scope={}) on {} has no resolvable subject for tenant '{}' — "
                    + "charging the tenant bucket for key '{}'", scope,
                    pjp.getSignature().toShortString(), tenantId, key);
        }
        log.trace("@RateLimit check tenant='{}' key='{}' scope={} subject='{}'",
                tenantId, key, scope, subject);
        rateLimiter.acquireOrThrow(tenantId, key, scope, subject);
        return pjp.proceed();
    }

    /**
     * Resolves the subject for a scoped {@code @RateLimit}. Returns {@code null} when there is no
     * resolver or nothing to resolve, which makes the caller charge the tenant bucket.
     */
    private String resolveSubject(RateLimitScope scope, String tenantId, String key, ProceedingJoinPoint pjp) {
        if (subjectResolver == null) {
            return null;
        }
        try {
            java.util.Optional<String> resolved = switch (scope) {
                case USER -> subjectResolver.currentUser();
                case IP -> subjectResolver.currentIpAddress();
                default -> java.util.Optional.<String>empty();
            };
            return resolved.filter(s -> !s.isBlank()).orElse(null);
        } catch (RuntimeException e) {
            // A broken resolver must not fail the business call, and must not bypass the limit:
            // fall back to the tenant bucket.
            log.warn("Rate-limit subject resolver failed for tenant '{}' key '{}' ({} scope) — "
                    + "charging the tenant bucket: {}", tenantId, key, scope, e.getMessage());
            return null;
        }
    }
}
