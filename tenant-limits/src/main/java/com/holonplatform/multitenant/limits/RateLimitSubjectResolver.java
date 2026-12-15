package com.holonplatform.multitenant.limits;

import java.util.Optional;

/**
 * Resolves the subject a {@link RateLimitScope#USER} / {@link RateLimitScope#IP} bucket is
 * charged against.
 *
 * <p>Kept as an SPI rather than hard-wiring Spring Security and the servlet API into the limiter:
 * a batch job that rate-limits per integration, or an application with its own principal model,
 * can register a resolver bean and get per-subject buckets without depending on the web stack.
 *
 * <p>Returning {@link Optional#empty()} is always legitimate (there is no request, nobody is
 * authenticated). The caller then falls back to the tenant bucket — never to "allow".
 *
 * @since 1.1.0
 */
public interface RateLimitSubjectResolver {

    /**
     * The identifier of the authenticated user of the current call, if any.
     *
     * @return the user id, or empty when nobody is authenticated
     */
    Optional<String> currentUser();

    /**
     * The client IP address of the current call, if any.
     *
     * @return the client IP, or empty when the current thread is not serving a request
     */
    Optional<String> currentIpAddress();
}
