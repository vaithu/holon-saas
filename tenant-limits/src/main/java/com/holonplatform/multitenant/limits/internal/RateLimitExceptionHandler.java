package com.holonplatform.multitenant.limits.internal;

import com.holonplatform.multitenant.limits.RateLimitErrorResponse;
import com.holonplatform.multitenant.limits.RateLimitExceededException;
import com.holonplatform.multitenant.limits.RateLimitMetricsRecorder;
import com.holonplatform.multitenant.limits.RateLimitResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;

import java.util.Objects;

/**
 * Translates {@link RateLimitExceededException} into an HTTP {@code 429 Too Many Requests}
 * response carrying the standard rate-limit headers.
 *
 * <p>Before this, {@code RateLimitResult} was computed by the limiter and then discarded: the
 * exception reached the client as a {@code 500} with no way to know when to retry. The headers
 * set here are the ones clients and gateways actually read:
 * <ul>
 *   <li>{@code Retry-After} — seconds until a permit is available again (RFC 9110 §10.2.3),
 *       rounded up and never below 1 so a client does not retry immediately in a tight loop;</li>
 *   <li>{@code X-RateLimit-Limit} — requests allowed per window;</li>
 *   <li>{@code X-RateLimit-Remaining} — permits left in this window (always 0 on a rejection);
 *       {@code Long.MAX_VALUE} for an unlimited plan is reported as no header rather than as
 *       {@code 9223372036854775807};</li>
 *   <li>{@code X-RateLimit-Reset} — epoch <em>seconds</em> when the window resets.</li>
 * </ul>
 *
 * <p>Registered as a bean by {@code TenantRateLimitAutoConfiguration} only in a servlet web
 * application, and only when Spring MVC is present. Applications that render errors themselves
 * can replace this bean.
 *
 * <p>The rejection is also recorded through {@link RateLimitMetricsRecorder}; a metrics failure
 * is swallowed so it can never turn a {@code 429} into a {@code 500}.
 *
 * @since 1.1.0
 */
@ControllerAdvice
public class RateLimitExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(RateLimitExceptionHandler.class);

    private final RateLimitMetricsRecorder metricsRecorder;

    public RateLimitExceptionHandler(RateLimitMetricsRecorder metricsRecorder) {
        this.metricsRecorder = Objects.requireNonNull(metricsRecorder, "metricsRecorder must not be null");
    }

    @ExceptionHandler(RateLimitExceededException.class)
    public ResponseEntity<RateLimitErrorResponse> handleRateLimitExceeded(RateLimitExceededException ex) {
        RateLimitResult result = ex.getResult();
        long nowMs = System.currentTimeMillis();
        long retryAfterMs = ex.getRetryAfterMs(nowMs);

        recordRejection(ex.getLimitKey(), result);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(HttpHeaders.RETRY_AFTER, Long.toString(Math.max(1L, (retryAfterMs + 999L) / 1000L)));
        if (ex.getLimitPerWindow() > 0L) {
            headers.set("X-RateLimit-Limit", Long.toString(ex.getLimitPerWindow()));
        }
        if (result.remaining() >= 0L && result.remaining() < Long.MAX_VALUE) {
            headers.set("X-RateLimit-Remaining", Long.toString(result.remaining()));
        }
        headers.set("X-RateLimit-Reset", Long.toString(result.resetAtEpochMs() / 1000L));

        RateLimitErrorResponse body = new RateLimitErrorResponse(
                RateLimitErrorResponse.ERROR_CODE, ex.getMessage(), ex.getTenantId(), ex.getLimitKey(),
                ex.getLimitPerWindow(), ex.getWindowSeconds(), retryAfterMs, result.resetAtEpochMs());
        log.debug("Rate limit rejection surfaced as 429 for tenant '{}' key '{}' (retry after {} ms)",
                ex.getTenantId(), ex.getLimitKey(), retryAfterMs);
        return new ResponseEntity<>(body, headers, HttpStatus.TOO_MANY_REQUESTS);
    }

    private void recordRejection(String limitKey, RateLimitResult result) {
        try {
            metricsRecorder.recordRejection(limitKey, result);
        } catch (RuntimeException e) {
            log.warn("Could not record rate-limit rejection metric for key '{}': {}", limitKey, e.getMessage());
        }
    }
}
