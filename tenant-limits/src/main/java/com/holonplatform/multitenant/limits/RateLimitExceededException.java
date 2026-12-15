package com.holonplatform.multitenant.limits;

/**
 * Thrown when a tenant has exhausted its rate-limit quota.
 *
 * <p>Callers should translate this to HTTP {@code 429 Too Many Requests}. The response needs
 * more than a status code to be useful to a client, so the exception carries the
 * {@link RateLimitResult} that denied the request — {@link #getResult()},
 * {@link #getRemaining()}, {@link #getResetAtEpochMs()} and {@link #getRetryAfterMs()} are what
 * {@code Retry-After} and {@code X-RateLimit-Remaining}/{@code -Reset} headers are built from.
 * Before this, the limiter computed that information and threw it away.
 */
public class RateLimitExceededException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String tenantId;
    private final String limitKey;
    private final long   limitPerWindow;
    private final long   windowSeconds;
    private final RateLimitResult result;

    /**
     * Creates the exception without a {@link RateLimitResult}.
     *
     * <p>The result is synthesised as "denied, no tokens left, available again at the end of the
     * current window", which is the best information available from the arguments.
     *
     * @param tenantId       the tenant; must not be null
     * @param limitKey       the rate-limit key; must not be null
     * @param limitPerWindow maximum requests per window
     * @param windowSeconds  window length in seconds
     */
    public RateLimitExceededException(String tenantId, String limitKey,
            long limitPerWindow, long windowSeconds) {
        this(tenantId, limitKey, limitPerWindow, windowSeconds,
                RateLimitResult.denied(System.currentTimeMillis() + windowSeconds * 1000L),
                String.format("Rate limit exceeded for tenant '%s' on '%s': limit=%d per %ds",
                        tenantId, limitKey, limitPerWindow, windowSeconds));
    }

    /**
     * Creates the exception carrying the result that denied the request.
     *
     * @param tenantId       the tenant; must not be null
     * @param limitKey       the rate-limit key; must not be null
     * @param limitPerWindow maximum requests per window
     * @param windowSeconds  window length in seconds
     * @param result         the denial result, with remaining tokens and reset time
     */
    public RateLimitExceededException(String tenantId, String limitKey,
            long limitPerWindow, long windowSeconds, RateLimitResult result) {
        this(tenantId, limitKey, limitPerWindow, windowSeconds, result,
                String.format("Rate limit exceeded for tenant '%s' on '%s': limit=%d per %ds",
                        tenantId, limitKey, limitPerWindow, windowSeconds));
    }

    /**
     * Creates the exception carrying the result that denied the request and an explicit message.
     *
     * @param tenantId       the tenant; must not be null
     * @param limitKey       the rate-limit key; must not be null
     * @param limitPerWindow maximum requests per window
     * @param windowSeconds  window length in seconds
     * @param result         the denial result, with remaining tokens and reset time
     * @param message        the message to expose
     */
    public RateLimitExceededException(String tenantId, String limitKey,
            long limitPerWindow, long windowSeconds, RateLimitResult result, String message) {
        super(message);
        this.tenantId       = tenantId;
        this.limitKey       = limitKey;
        this.limitPerWindow = limitPerWindow;
        this.windowSeconds  = windowSeconds;
        this.result = result != null
                ? result
                : RateLimitResult.denied(System.currentTimeMillis() + windowSeconds * 1000L);
    }

    public String getTenantId()       { return tenantId; }
    public String getLimitKey()       { return limitKey; }
    public long   getLimitPerWindow() { return limitPerWindow; }
    public long   getWindowSeconds()  { return windowSeconds; }

    /**
     * Returns the result that denied the request: {@code allowed=false} with the remaining
     * (zero) and the reset timestamp. Never null.
     */
    public RateLimitResult getResult() { return result; }

    /** Tokens remaining in the bucket when the request was denied (0). */
    public long getRemaining() { return result.remaining(); }

    /** Epoch milliseconds at which a token becomes available again. */
    public long getResetAtEpochMs() { return result.resetAtEpochMs(); }

    /**
     * Returns the number of milliseconds to advertise in a {@code Retry-After} header.
     *
     * @param nowMs current epoch milliseconds
     * @return milliseconds until a token is available, never negative
     */
    public long getRetryAfterMs(long nowMs) { return result.retryAfterMs(nowMs); }

    /**
     * Returns the number of milliseconds to advertise in a {@code Retry-After} header, relative
     * to the current time.
     */
    public long getRetryAfterMs() { return result.retryAfterMs(System.currentTimeMillis()); }
}
