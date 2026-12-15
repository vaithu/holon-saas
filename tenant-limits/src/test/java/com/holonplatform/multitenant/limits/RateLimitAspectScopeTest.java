package com.holonplatform.multitenant.limits;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.limits.annotation.RateLimit;
import com.holonplatform.multitenant.limits.internal.RateLimitAspect;
import com.holonplatform.multitenant.limits.internal.TokenBucketRateLimiter;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.Signature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests for the subject-scoped branch of {@link RateLimitAspect}: per-user buckets, and the
 * documented fallback to the tenant bucket when no subject can be resolved.
 */
class RateLimitAspectScopeTest {

    private static final String TENANT = "acme";
    private static final String KEY = TenantLimitKeys.API_REQUESTS;

    private final TokenBucketRateLimiter limiter = new TokenBucketRateLimiter();

    RateLimitAspectScopeTest() {
        limiter.registerDefinition(KEY, TenantRateLimiter.LimitDefinition.perMinute(1));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    /** Carries the annotation under test; never actually invoked. */
    @RateLimit(key = KEY, scope = RateLimitScope.USER)
    void perUserEndpoint() {
        // test fixture
    }

    private RateLimit annotation() throws NoSuchMethodException {
        Method method = RateLimitAspectScopeTest.class.getDeclaredMethod("perUserEndpoint");
        return method.getAnnotation(RateLimit.class);
    }

    private ProceedingJoinPoint joinPoint() throws Throwable {
        ProceedingJoinPoint pjp = mock(ProceedingJoinPoint.class);
        Signature signature = mock(Signature.class);
        when(pjp.getSignature()).thenReturn(signature);
        when(signature.toShortString()).thenReturn("RateLimitAspectScopeTest.perUserEndpoint()");
        when(pjp.proceed()).thenReturn("ok");
        return pjp;
    }

    private void bindTenant() {
        TenantContext.set(TenantDetails.builder(TENANT)
                .plan(TenantPlan.FREE).status(TenantStatus.ACTIVE).build());
    }

    @Test
    @DisplayName("USER scope charges the resolved user's own bucket")
    void userScope_chargesPerUserBucket() throws Throwable {
        bindTenant();
        RateLimitSubjectResolver resolver = new RateLimitSubjectResolver() {
            @Override public Optional<String> currentUser() { return Optional.of("alice"); }
            @Override public Optional<String> currentIpAddress() { return Optional.empty(); }
        };
        RateLimitAspect aspect = new RateLimitAspect(limiter, resolver);

        assertThatCode(() -> aspect.enforce(joinPoint(), annotation())).doesNotThrowAnyException();
        // Alice's single permit is gone, so the second call is rejected...
        assertThatThrownBy(() -> aspect.enforce(joinPoint(), annotation()))
                .isInstanceOf(RateLimitExceededException.class)
                .satisfies(ex -> assertThat(((RateLimitExceededException) ex).getLimitKey())
                        .isEqualTo("api.requests#user:alice"));
        // ...while the tenant bucket is untouched.
        assertThat(limiter.attempt(TENANT, KEY).allowed()).isTrue();
    }

    @Test
    @DisplayName("with no resolvable subject the tenant bucket is charged (never a bypass)")
    void missingSubject_fallsBackToTenantBucket() throws Throwable {
        bindTenant();
        RateLimitSubjectResolver resolver = new RateLimitSubjectResolver() {
            @Override public Optional<String> currentUser() { return Optional.empty(); }
            @Override public Optional<String> currentIpAddress() { return Optional.empty(); }
        };
        RateLimitAspect aspect = new RateLimitAspect(limiter, resolver);

        assertThatCode(() -> aspect.enforce(joinPoint(), annotation())).doesNotThrowAnyException();
        assertThat(limiter.attempt(TENANT, KEY).allowed()).isFalse();
    }

    @Test
    @DisplayName("a throwing resolver falls back to the tenant bucket and does not fail the call")
    void brokenResolver_fallsBackWithoutFailing() throws Throwable {
        bindTenant();
        RateLimitSubjectResolver resolver = new RateLimitSubjectResolver() {
            @Override public Optional<String> currentUser() { throw new IllegalStateException("boom"); }
            @Override public Optional<String> currentIpAddress() { return Optional.empty(); }
        };
        RateLimitAspect aspect = new RateLimitAspect(limiter, resolver);

        assertThatCode(() -> aspect.enforce(joinPoint(), annotation())).doesNotThrowAnyException();
    }
}
