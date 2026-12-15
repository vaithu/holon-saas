package com.holonplatform.multitenant.limits.config;

import com.holonplatform.multitenant.limits.RateLimitMetricsRecorder;
import com.holonplatform.multitenant.limits.RateLimitSubjectResolver;
import com.holonplatform.multitenant.limits.TenantLimitKeys;
import com.holonplatform.multitenant.limits.TenantRateLimiter;
import com.holonplatform.multitenant.limits.internal.DefaultRateLimitSubjectResolver;
import com.holonplatform.multitenant.limits.internal.MicrometerRateLimitMetricsRecorder;
import com.holonplatform.multitenant.limits.internal.RateLimitAspect;
import com.holonplatform.multitenant.limits.internal.RateLimitExceptionHandler;
import com.holonplatform.multitenant.limits.internal.TokenBucketRateLimiter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Spring Boot auto-configuration for the tenant rate-limiting subsystem.
 *
 * <h2>What is registered</h2>
 * <ol>
 *   <li>A {@link TokenBucketRateLimiter} pre-loaded with the {@link TenantLimitKeys}
 *       default {@link TenantRateLimiter.LimitDefinition}s.</li>
 *   <li>A {@link RateLimitAspect} bean — only when AspectJ is on the classpath and
 *       no custom {@link RateLimitAspect} bean is present.</li>
 * </ol>
 *
 * <h2>Properties</h2>
 * <table>
 *   <caption>Rate-limit properties</caption>
 *   <tr><th>Property</th><th>Default</th><th>Meaning</th></tr>
 *   <tr>
 *     <td><code>holon.tenant.rate-limit.deny-unknown-keys</code></td>
 *     <td><code>true</code></td>
 *     <td>What happens when a request uses a key with no registered limit definition. With the
 *         default ({@code true}) the request is denied (fail closed) and an error naming the key
 *         is logged; with {@code false} the request is allowed and a warning is logged. Neither
 *         case throws {@code IllegalArgumentException} on the request path.</td>
 *   </tr>
 * </table>
 *
 * <p>Override any of these beans in your application context to customise per-plan
 * limits or swap the storage backend. Note that this default limiter keeps its buckets in the
 * local JVM: with several application instances each one enforces the limit independently. Use
 * the Redis-backed limiter from {@code tenant-cache-redis} when the limit must hold across
 * instances.
 *
 * <h2>Subject-scoped limits</h2>
 * <p>{@code @RateLimit(scope = RateLimitScope.USER | IP)} needs a
 * {@link RateLimitSubjectResolver}; {@link DefaultRateLimitSubjectResolver} is registered by
 * default and reads Spring Security and the servlet request reflectively, so a non-web or
 * non-security application still starts (scoped limits then fall back to the tenant bucket).
 *
 * <h2>HTTP 429</h2>
 * <p>When Spring MVC is on the classpath a {@link RateLimitExceptionHandler} is registered, which
 * turns {@code RateLimitExceededException} into {@code 429 Too Many Requests} with
 * {@code Retry-After} / {@code X-RateLimit-Limit} / {@code X-RateLimit-Remaining} /
 * {@code X-RateLimit-Reset} headers and a {@code RateLimitErrorResponse} body instead of letting
 * it escape as a 500. Rejections are counted in
 * {@code holon.tenant.rate-limit.rejections} when Micrometer is present
 * ({@code holon.tenant.rate-limit.metrics-enabled=false} disables that).
 */
@AutoConfiguration
// The metrics section conditions on a MeterRegistry contributed by Boot's own auto-configuration;
// @ConditionalOnBean is evaluated in auto-configuration order, so without this ordering the
// recorder would never be registered. Referenced by name because the package moved between Boot
// 3 and Boot 4; unknown names are ignored.
@AutoConfigureAfter(name = {
        "org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.export.simple.SimpleMetricsExportAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.export.simple.SimpleMetricsExportAutoConfiguration"
})
public class TenantRateLimitAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(TenantRateLimiter.class)
    public TokenBucketRateLimiter tenantRateLimiter(
            @Value("${holon.tenant.rate-limit.deny-unknown-keys:true}") boolean denyUnknownKeys) {
        TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(
                TokenBucketRateLimiter.DEFAULT_IDLE_EVICTION,
                TokenBucketRateLimiter.DEFAULT_MAX_BUCKETS,
                denyUnknownKeys);
        // Register well-known defaults
        limiter.registerDefinition(TenantLimitKeys.API_REQUESTS,       TenantLimitKeys.API_REQUESTS_DEFAULT);
        limiter.registerDefinition(TenantLimitKeys.EMAIL_SENDS,        TenantLimitKeys.EMAIL_SENDS_DEFAULT);
        limiter.registerDefinition(TenantLimitKeys.FILE_UPLOADS,       TenantLimitKeys.FILE_UPLOADS_DEFAULT);
        limiter.registerDefinition(TenantLimitKeys.REPORT_EXPORTS,     TenantLimitKeys.REPORT_EXPORTS_DEFAULT);
        limiter.registerDefinition(TenantLimitKeys.WEBHOOK_DELIVERIES, TenantLimitKeys.WEBHOOK_DELIVERIES_DEFAULT);
        return limiter;
    }

    @Bean
    @ConditionalOnMissingBean(RateLimitAspect.class)
    @ConditionalOnClass(name = "org.aspectj.lang.annotation.Aspect")
    public RateLimitAspect rateLimitAspect(TenantRateLimiter rateLimiter,
                                           ObjectProvider<RateLimitSubjectResolver> subjectResolver) {
        return new RateLimitAspect(rateLimiter, subjectResolver.getIfAvailable());
    }

    /**
     * Default resolver for {@code @RateLimit(scope = USER | IP)}. Reads Spring Security and the
     * servlet request reflectively, so this module never needs them as compile dependencies.
     * Replace it to charge buckets against your own principal model (e.g. API-key id).
     */
    @Bean
    @ConditionalOnMissingBean(RateLimitSubjectResolver.class)
    public RateLimitSubjectResolver rateLimitSubjectResolver() {
        return new DefaultRateLimitSubjectResolver();
    }

    // ── Metrics (optional) ────────────────────────────────────────────────────

    /**
     * Isolated in a nested configuration class gated by {@code @ConditionalOnClass} so Micrometer
     * is never resolved when it is not on the classpath.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(MeterRegistry.class)
    static class RateLimitMetricsConfiguration {

        @Bean
        @ConditionalOnBean(MeterRegistry.class)
        @ConditionalOnMissingBean(RateLimitMetricsRecorder.class)
        @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
                prefix = "holon.tenant.rate-limit", name = "metrics-enabled",
                havingValue = "true", matchIfMissing = true)
        public RateLimitMetricsRecorder micrometerRateLimitMetricsRecorder(MeterRegistry meterRegistry) {
            return new MicrometerRateLimitMetricsRecorder(meterRegistry);
        }
    }

    // ── HTTP 429 (optional) ───────────────────────────────────────────────────

    /**
     * Registered only when Spring MVC and the servlet API are on the classpath; a reactive or
     * non-web application keeps the plain exception. A no-op metrics recorder is supplied when
     * Micrometer is absent, so the handler has a bean to inject in either case.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = {
            "org.springframework.web.servlet.HandlerExceptionResolver",
            "jakarta.servlet.http.HttpServletResponse" })
    static class RateLimitWebConfiguration {

        @Bean
        @ConditionalOnMissingBean(RateLimitExceptionHandler.class)
        public RateLimitExceptionHandler rateLimitExceptionHandler(
                ObjectProvider<RateLimitMetricsRecorder> metricsRecorder) {
            return new RateLimitExceptionHandler(
                    metricsRecorder.getIfAvailable(RateLimitMetricsRecorder::noop));
        }
    }
}
