package com.holonplatform.multitenant.limits;

/**
 * JSON body of the {@code 429 Too Many Requests} response produced for a
 * {@link RateLimitExceededException}.
 *
 * <p>The same numbers are published as {@code Retry-After} / {@code X-RateLimit-*} response
 * headers; they are repeated here because a client that logs only the body (or a gateway that
 * strips headers) must still be able to back off correctly.
 *
 * @param error            stable machine-readable code, always {@code "rate_limit_exceeded"}
 * @param message          human-readable explanation
 * @param tenantId         the tenant whose budget was exhausted
 * @param limitKey         the configured key, or the scoped key ({@code api.requests#user:alice})
 * @param limitPerWindow   requests allowed per window
 * @param windowSeconds    window length in seconds
 * @param retryAfterMs     milliseconds until a permit is available again
 * @param resetAtEpochMs   epoch-millisecond timestamp of the window reset
 * @since 1.1.0
 */
public record RateLimitErrorResponse(String error,
                                    String message,
                                    String tenantId,
                                    String limitKey,
                                    long limitPerWindow,
                                    long windowSeconds,
                                    long retryAfterMs,
                                    long resetAtEpochMs) {

    /** Machine-readable error code carried in every rate-limit rejection body. */
    public static final String ERROR_CODE = "rate_limit_exceeded";
}
