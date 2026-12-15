package com.holonplatform.multitenant.limits;

/**
 * What a rate limit is charged against, in addition to the tenant it belongs to.
 *
 * <p>Every bucket lives inside the current tenant — a tenant's budget is never shared with
 * another tenant's. The scope selects the <em>subject</em> inside that tenant:
 * <ul>
 *   <li>{@link #TENANT} — one bucket per tenant and key. Fair share of an API quota for the
 *       whole tenant; the original behaviour and still the default.</li>
 *   <li>{@link #USER} — one bucket per (tenant, key, authenticated user). A tenant with a
 *       shared API budget cannot have one runaway integration or script consume all of it.</li>
 *   <li>{@link #IP} — one bucket per (tenant, key, client IP). Protects against a single
 *       source hammering the API from many accounts.</li>
 * </ul>
 *
 * <p>Scoped buckets are <em>additional</em> to the tenant bucket, not replacements:
 * {@code @RateLimit(key = "api.requests", scope = RateLimitScope.USER)} charges the user's
 * bucket for that key. Applications that want both limits declare two annotated boundaries or
 * call the limiter twice — the framework will not silently invent a second limit nobody
 * configured.
 *
 * <p>When the subject cannot be resolved (no authenticated user, no servlet request), the
 * request is charged to the tenant bucket instead of failing or being let through uncharged:
 * a missing subject must never become a rate-limit bypass.
 *
 * @since 1.1.0
 */
public enum RateLimitScope {

    /** One bucket per tenant and key (default). */
    TENANT,

    /** One bucket per tenant, key and authenticated user. */
    USER,

    /** One bucket per tenant, key and client IP address. */
    IP
}
