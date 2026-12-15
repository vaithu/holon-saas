package com.holonplatform.multitenant.limits;

import com.holonplatform.multitenant.limits.internal.TokenBucketRateLimiter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.*;

/**
 * Unit tests for {@link TokenBucketRateLimiter}.
 */
class TokenBucketRateLimiterTest {

    private TokenBucketRateLimiter limiter;

    @BeforeEach
    void setUp() {
        limiter = new TokenBucketRateLimiter();
        // 3 requests per minute — small capacity for easy assertion
        limiter.registerDefinition("test.api", TenantRateLimiter.LimitDefinition.perMinute(3));
        // 1 req per second
        limiter.registerDefinition("test.fast", TenantRateLimiter.LimitDefinition.perSecond(1));
    }

    // ── Basic allow / deny ────────────────────────────────────────────────────

    @Test
    @DisplayName("tryAcquire allows requests up to capacity")
    void tryAcquire_allowsUpToCapacity() {
        assertThat(limiter.tryAcquire("acme", "test.api")).isTrue();
        assertThat(limiter.tryAcquire("acme", "test.api")).isTrue();
        assertThat(limiter.tryAcquire("acme", "test.api")).isTrue();
    }

    @Test
    @DisplayName("tryAcquire denies when bucket is exhausted")
    void tryAcquire_deniesWhenExhausted() {
        limiter.tryAcquire("acme", "test.api");
        limiter.tryAcquire("acme", "test.api");
        limiter.tryAcquire("acme", "test.api");
        // 4th should be denied
        assertThat(limiter.tryAcquire("acme", "test.api")).isFalse();
    }

    @Test
    @DisplayName("acquireOrThrow throws RateLimitExceededException when exhausted")
    void acquireOrThrow_throwsWhenExhausted() {
        limiter.tryAcquire("acme", "test.api");
        limiter.tryAcquire("acme", "test.api");
        limiter.tryAcquire("acme", "test.api");
        assertThatExceptionOfType(RateLimitExceededException.class)
                .isThrownBy(() -> limiter.acquireOrThrow("acme", "test.api"))
                .satisfies(ex -> {
                    assertThat(ex.getTenantId()).isEqualTo("acme");
                    assertThat(ex.getLimitKey()).isEqualTo("test.api");
                    assertThat(ex.getLimitPerWindow()).isEqualTo(3);
                });
    }

    // ── Tenant isolation ─────────────────────────────���────────────────────────

    @Test
    @DisplayName("tenants have independent buckets")
    void tenants_haveIndependentBuckets() {
        limiter.tryAcquire("acme", "test.api");
        limiter.tryAcquire("acme", "test.api");
        limiter.tryAcquire("acme", "test.api");
        // acme bucket is empty; beta bucket is untouched
        assertThat(limiter.tryAcquire("beta", "test.api")).isTrue();
    }

    // ── remaining ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("remaining decrements on each acquire")
    void remaining_decrementsOnAcquire() {
        assertThat(limiter.remaining("acme", "test.api")).isEqualTo(3);
        limiter.tryAcquire("acme", "test.api");
        assertThat(limiter.remaining("acme", "test.api")).isEqualTo(2);
    }

    @Test
    @DisplayName("remaining returns full capacity for new tenant")
    void remaining_fullCapacityForNewTenant() {
        assertThat(limiter.remaining("new-tenant", "test.api")).isEqualTo(3);
    }

    // ── reset ─────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("reset restores full bucket capacity")
    void reset_restoresBucket() {
        limiter.tryAcquire("acme", "test.api");
        limiter.tryAcquire("acme", "test.api");
        limiter.tryAcquire("acme", "test.api");
        assertThat(limiter.tryAcquire("acme", "test.api")).isFalse();
        limiter.reset("acme", "test.api");
        assertThat(limiter.tryAcquire("acme", "test.api")).isTrue();
    }

    // ── getDefinition ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("getDefinition returns registered definition")
    void getDefinition_returnsRegistered() {
        TenantRateLimiter.LimitDefinition def = limiter.getDefinition("test.api");
        assertThat(def.maxRequests()).isEqualTo(3);
    }

    @Test
    @DisplayName("getDefinition throws for unknown key")
    void getDefinition_throwsForUnknownKey() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> limiter.getDefinition("unknown.key"));
    }

    // ── Idle eviction (memory bound) ──────────────────────────────────────────

    @Test
    @DisplayName("trackedBucketCount reflects active buckets and 0 when none touched")
    void trackedBucketCount_reflectsActiveBuckets() {
        assertThat(limiter.trackedBucketCount()).isZero();
        limiter.tryAcquire("acme", "test.api");
        limiter.tryAcquire("beta", "test.api");
        assertThat(limiter.trackedBucketCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("buckets idle past the configured eviction period are evicted, and reappear full")
    void idleBuckets_areEvictedAndReappearFull() throws InterruptedException {
        TokenBucketRateLimiter shortLived = new TokenBucketRateLimiter(Duration.ofMillis(50), 100_000);
        shortLived.registerDefinition("test.api", TenantRateLimiter.LimitDefinition.perMinute(3));

        shortLived.tryAcquire("acme", "test.api");
        shortLived.tryAcquire("acme", "test.api");
        assertThat(shortLived.remaining("acme", "test.api")).isEqualTo(1);

        Thread.sleep(200);
        shortLived.cleanUp();
        assertThat(shortLived.trackedBucketCount()).isZero();

        // Evicted bucket is indistinguishable from a never-touched one: back to full capacity.
        assertThat(shortLived.remaining("acme", "test.api")).isEqualTo(3);
    }

    @Test
    @DisplayName("total bucket count is capped at the configured maximum")
    void bucketCount_isCappedAtConfiguredMaximum() {
        TokenBucketRateLimiter bounded = new TokenBucketRateLimiter(Duration.ofHours(1), 5);
        bounded.registerDefinition("test.api", TenantRateLimiter.LimitDefinition.perMinute(3));

        for (int i = 0; i < 50; i++) {
            bounded.tryAcquire("tenant-" + i, "test.api");
        }
        bounded.cleanUp();

        assertThat(bounded.trackedBucketCount()).isLessThanOrEqualTo(5);
    }

    // ── attempt() metadata ────────────────────────────────────────────────────

    @Test
    @DisplayName("attempt returns remaining tokens and a reset time for an allowed request")
    void attempt_allowed_carriesRemainingAndReset() {
        RateLimitResult result = limiter.attempt("acme", "test.api");
        assertThat(result.allowed()).isTrue();
        assertThat(result.remaining()).isEqualTo(2);
        assertThat(result.resetAtEpochMs())
                .isGreaterThanOrEqualTo(System.currentTimeMillis());
    }

    @Test
    @DisplayName("attempt reports when the next token appears when the request is denied")
    void attempt_denied_resetIsWhenNextTokenAppears() {
        limiter.registerDefinition("test.slow", TenantRateLimiter.LimitDefinition.perHour(1));
        assertThat(limiter.attempt("acme", "test.slow").allowed()).isTrue();

        long beforeMs = System.currentTimeMillis();
        RateLimitResult denied = limiter.attempt("acme", "test.slow");
        assertThat(denied.allowed()).isFalse();
        assertThat(denied.remaining()).isZero();
        // A 1-per-hour bucket needs the best part of an hour to earn the next whole token.
        assertThat(denied.resetAtEpochMs()).isGreaterThan(beforeMs + 59 * 60_000L);
        assertThat(denied.retryAfterMs(beforeMs)).isPositive();
    }

    @Test
    @DisplayName("acquireOrThrow exposes the RateLimitResult needed for 429 headers")
    void acquireOrThrow_carriesResult() {
        limiter.tryAcquire("acme", "test.fast");
        assertThatExceptionOfType(RateLimitExceededException.class)
                .isThrownBy(() -> limiter.acquireOrThrow("acme", "test.fast"))
                .satisfies(ex -> {
                    assertThat(ex.getResult().allowed()).isFalse();
                    assertThat(ex.getRemaining()).isZero();
                    assertThat(ex.getResetAtEpochMs())
                            .isGreaterThan(System.currentTimeMillis() - 1_000L);
                    assertThat(ex.getRetryAfterMs()).isBetween(0L, 2_000L);
                });
    }

    // ── Unknown key policy ────────────────────────────────────────────────────

    @Test
    @DisplayName("an unregistered key is denied instead of throwing IllegalArgumentException")
    void unknownKey_isDeniedByDefault() {
        assertThat(limiter.isDenyUnknownKeys()).isTrue();

        assertThat(limiter.tryAcquire("acme", "unknown.key")).isFalse();

        RateLimitResult result = limiter.attempt("acme", "unknown.key");
        assertThat(result.allowed()).isFalse();
        assertThat(result.remaining()).isZero();
        assertThat(limiter.remaining("acme", "unknown.key")).isZero();
    }

    @Test
    @DisplayName("acquireOrThrow on an unregistered key throws RateLimitExceededException, not IAE")
    void unknownKey_acquireOrThrow_isRateLimitFailure() {
        assertThatExceptionOfType(RateLimitExceededException.class)
                .isThrownBy(() -> limiter.acquireOrThrow("acme", "unknown.key"))
                .satisfies(ex -> {
                    assertThat(ex.getLimitKey()).isEqualTo("unknown.key");
                    assertThat(ex.getResult().allowed()).isFalse();
                });
    }

    @Test
    @DisplayName("unregistered keys can be allowed explicitly with denyUnknownKeys=false")
    void unknownKey_canBeAllowedByPolicy() {
        TokenBucketRateLimiter permissive = new TokenBucketRateLimiter(
                TokenBucketRateLimiter.DEFAULT_IDLE_EVICTION,
                TokenBucketRateLimiter.DEFAULT_MAX_BUCKETS,
                false);
        permissive.registerDefinition("test.api", TenantRateLimiter.LimitDefinition.perMinute(3));

        assertThat(permissive.isDenyUnknownKeys()).isFalse();
        assertThat(permissive.tryAcquire("acme", "unknown.key")).isTrue();
        assertThat(permissive.attempt("acme", "unknown.key").remaining())
                .isEqualTo(Long.MAX_VALUE);
        assertThat(permissive.remaining("acme", "unknown.key")).isEqualTo(Long.MAX_VALUE);
        assertThatCode(() -> permissive.acquireOrThrow("acme", "unknown.key"))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("findDefinition is the non-throwing lookup; getDefinition stays strict")
    void unknownKey_findDefinitionIsOptional() {
        assertThat(limiter.findDefinition("unknown.key")).isEmpty();
        assertThat(limiter.findDefinition("test.api")).isPresent();
    }

    // ── Null guards ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("tryAcquire throws NPE for null tenantId")
    void tryAcquire_nullTenantId_throws() {
        assertThatNullPointerException()
                .isThrownBy(() -> limiter.tryAcquire(null, "test.api"));
    }

    @Test
    @DisplayName("tryAcquire throws NPE for null key")
    void tryAcquire_nullKey_throws() {
        assertThatNullPointerException()
                .isThrownBy(() -> limiter.tryAcquire("acme", null));
    }

    // ── Refill (fast window) ──────────────────────────────────────────────────

    @Test
    @DisplayName("bucket refills after window elapses")
    void bucket_refillsAfterWindow() throws InterruptedException {
        // Use 1-per-second limit; exhaust, wait 1.1s, try again
        limiter.tryAcquire("acme", "test.fast");
        assertThat(limiter.tryAcquire("acme", "test.fast")).isFalse();
        Thread.sleep(1100);
        assertThat(limiter.tryAcquire("acme", "test.fast")).isTrue();
    }
}

