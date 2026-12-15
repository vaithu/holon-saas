package com.holonplatform.multitenant.limits;

import com.holonplatform.multitenant.limits.internal.TokenBucketRateLimiter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * Tests that per-user and per-IP buckets are enforced while the limit definition stays registered
 * once on the base key.
 */
class ScopedRateLimitEnforcementTest {

    private static final String TENANT = "acme";
    private static final String KEY = TenantLimitKeys.API_REQUESTS;

    private TokenBucketRateLimiter limiter() {
        TokenBucketRateLimiter limiter = new TokenBucketRateLimiter();
        // Registered once, on the base key — no per-user registration anywhere.
        limiter.registerDefinition(KEY, TenantRateLimiter.LimitDefinition.perMinute(1));
        return limiter;
    }

    @Test
    @DisplayName("one user exhausting the bucket does not affect another user")
    void perUserBuckets_areIndependent() {
        TokenBucketRateLimiter limiter = limiter();

        assertThat(limiter.attempt(TENANT, KEY, RateLimitScope.USER, "alice").allowed()).isTrue();
        assertThat(limiter.attempt(TENANT, KEY, RateLimitScope.USER, "alice").allowed()).isFalse();
        // Bob has his own bucket for the same key.
        assertThat(limiter.attempt(TENANT, KEY, RateLimitScope.USER, "bob").allowed()).isTrue();
        // And the tenant bucket was never touched.
        assertThat(limiter.attempt(TENANT, KEY).allowed()).isTrue();
    }

    @Test
    @DisplayName("one IP exhausting the bucket does not affect another IP")
    void perIpBuckets_areIndependent() {
        TokenBucketRateLimiter limiter = limiter();

        assertThat(limiter.attempt(TENANT, KEY, RateLimitScope.IP, "10.0.0.1").allowed()).isTrue();
        assertThat(limiter.attempt(TENANT, KEY, RateLimitScope.IP, "10.0.0.1").allowed()).isFalse();
        assertThat(limiter.attempt(TENANT, KEY, RateLimitScope.IP, "10.0.0.2").allowed()).isTrue();
    }

    @Test
    @DisplayName("a blank subject charges the tenant bucket instead of bypassing the limit")
    void blankSubject_chargesTenantBucket() {
        TokenBucketRateLimiter limiter = limiter();

        assertThat(limiter.attempt(TENANT, KEY, RateLimitScope.USER, null).allowed()).isTrue();
        assertThat(limiter.attempt(TENANT, KEY).allowed()).isFalse();
    }

    @Test
    @DisplayName("the scoped rejection reports the scoped key and resolves the base definition")
    void scopedRejection_carriesScopedKeyAndBaseLimit() {
        TokenBucketRateLimiter limiter = limiter();
        limiter.acquireOrThrow(TENANT, KEY, RateLimitScope.USER, "alice");

        assertThatExceptionOfType(RateLimitExceededException.class)
                .isThrownBy(() -> limiter.acquireOrThrow(TENANT, KEY, RateLimitScope.USER, "alice"))
                .satisfies(ex -> {
                    assertThat(ex.getLimitKey()).isEqualTo("api.requests#user:alice");
                    assertThat(ex.getLimitPerWindow()).isEqualTo(1L);
                    assertThat(ex.getResult().allowed()).isFalse();
                });
    }

    @Test
    @DisplayName("a definition registered on an explicit scoped key still takes precedence")
    void explicitScopedDefinition_wins() {
        TokenBucketRateLimiter limiter = limiter();
        limiter.registerDefinition("api.requests#ip:10.0.0.9",
                TenantRateLimiter.LimitDefinition.perMinute(5));

        assertThat(limiter.getDefinition("api.requests#ip:10.0.0.9").maxRequests()).isEqualTo(5L);
        assertThat(limiter.getDefinition("api.requests#ip:10.0.0.1").maxRequests()).isEqualTo(1L);
    }
}
