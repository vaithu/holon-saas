package com.holonplatform.multitenant.limits;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for {@link ScopedRateLimitKeys}: the key encoding that carries a user/IP subject
 * into a limiter addressed by {@code (tenantId, key)}.
 */
class ScopedRateLimitKeysTest {

    @Test
    @DisplayName("TENANT scope leaves the key untouched")
    void tenantScope_returnsBaseKey() {
        assertThat(ScopedRateLimitKeys.compose("api.requests", RateLimitScope.TENANT, "alice"))
                .isEqualTo("api.requests");
    }

    @Test
    @DisplayName("USER and IP scopes encode the subject into the key")
    void scopes_encodeSubject() {
        assertThat(ScopedRateLimitKeys.compose("api.requests", RateLimitScope.USER, "alice"))
                .isEqualTo("api.requests#user:alice");
        assertThat(ScopedRateLimitKeys.compose("api.requests", RateLimitScope.IP, "10.0.0.1"))
                .isEqualTo("api.requests#ip:10.0.0.1");
    }

    @Test
    @DisplayName("a missing or blank subject falls back to the tenant bucket, never to unlimited")
    void missingSubject_fallsBackToTenantBucket() {
        assertThat(ScopedRateLimitKeys.compose("api.requests", RateLimitScope.USER, null))
                .isEqualTo("api.requests");
        assertThat(ScopedRateLimitKeys.compose("api.requests", RateLimitScope.USER, "  "))
                .isEqualTo("api.requests");
        assertThat(ScopedRateLimitKeys.compose("api.requests", null, "alice"))
                .isEqualTo("api.requests");
    }

    @Test
    @DisplayName("base key, scope and subject round-trip")
    void accessors_roundTrip() {
        String scoped = ScopedRateLimitKeys.compose("api.requests", RateLimitScope.USER, "alice");

        assertThat(ScopedRateLimitKeys.baseKey(scoped)).isEqualTo("api.requests");
        assertThat(ScopedRateLimitKeys.scopeOf(scoped)).contains(RateLimitScope.USER);
        assertThat(ScopedRateLimitKeys.subjectOf(scoped)).contains("alice");
    }

    @Test
    @DisplayName("an unscoped key reports no scope and no subject")
    void unscopedKey_hasNoScope() {
        assertThat(ScopedRateLimitKeys.baseKey("api.requests")).isEqualTo("api.requests");
        assertThat(ScopedRateLimitKeys.scopeOf("api.requests")).isEmpty();
        assertThat(ScopedRateLimitKeys.subjectOf("api.requests")).isEmpty();
        assertThat(ScopedRateLimitKeys.scopeOf("bogus#nonsense:x")).isEmpty();
    }
}
