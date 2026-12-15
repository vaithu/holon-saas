package com.holonplatform.multitenant.limits;

import com.holonplatform.multitenant.limits.internal.RateLimitExceptionHandler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * Tests for {@link RateLimitExceptionHandler}: the 429 status, the standard headers and the JSON
 * body built from the {@link RateLimitResult} the limiter computed.
 */
class RateLimitExceptionHandlerTest {

    private final RateLimitMetricsRecorder metrics = mock(RateLimitMetricsRecorder.class);
    private final RateLimitExceptionHandler handler = new RateLimitExceptionHandler(metrics);

    private static RateLimitExceededException exceeded(long resetAt) {
        return new RateLimitExceededException("acme", "api.requests#user:alice", 60L, 60L,
                RateLimitResult.denied(resetAt));
    }

    @Test
    @DisplayName("a rejection becomes 429 with Retry-After and X-RateLimit-* headers")
    void rejection_becomes429WithHeaders() {
        long resetAt = System.currentTimeMillis() + 5_000L;

        ResponseEntity<RateLimitErrorResponse> response =
                handler.handleRateLimitExceeded(exceeded(resetAt));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        HttpHeaders headers = response.getHeaders();
        assertThat(headers.getFirst(HttpHeaders.RETRY_AFTER)).isNotBlank();
        // Retry-After is in seconds, rounded up, never below 1.
        assertThat(Long.parseLong(headers.getFirst(HttpHeaders.RETRY_AFTER))).isBetween(1L, 6L);
        assertThat(headers.getFirst("X-RateLimit-Limit")).isEqualTo("60");
        assertThat(headers.getFirst("X-RateLimit-Remaining")).isEqualTo("0");
        assertThat(headers.getFirst("X-RateLimit-Reset")).isEqualTo(Long.toString(resetAt / 1000L));
    }

    @Test
    @DisplayName("the body repeats the numbers for clients that only read the body")
    void rejection_bodyCarriesTheResult() {
        long resetAt = System.currentTimeMillis() + 2_000L;

        RateLimitErrorResponse body = handler.handleRateLimitExceeded(exceeded(resetAt)).getBody();

        assertThat(body).isNotNull();
        assertThat(body.error()).isEqualTo(RateLimitErrorResponse.ERROR_CODE);
        assertThat(body.tenantId()).isEqualTo("acme");
        assertThat(body.limitKey()).isEqualTo("api.requests#user:alice");
        assertThat(body.limitPerWindow()).isEqualTo(60L);
        assertThat(body.windowSeconds()).isEqualTo(60L);
        assertThat(body.resetAtEpochMs()).isEqualTo(resetAt);
        assertThat(body.retryAfterMs()).isBetween(0L, 2_000L);
    }

    @Test
    @DisplayName("the rejection is recorded in metrics keyed by the scoped key")
    void rejection_isRecordedInMetrics() {
        handler.handleRateLimitExceeded(exceeded(System.currentTimeMillis() + 1_000L));

        verify(metrics).recordRejection(anyString(), any(RateLimitResult.class));
    }

    @Test
    @DisplayName("a metrics failure never turns the 429 into a 500")
    void metricsFailure_doesNotBreakTheResponse() {
        org.mockito.Mockito.doThrow(new IllegalStateException("registry closed"))
                .when(metrics).recordRejection(anyString(), any());

        ResponseEntity<RateLimitErrorResponse> response =
                handler.handleRateLimitExceeded(exceeded(System.currentTimeMillis() + 1_000L));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }
}
