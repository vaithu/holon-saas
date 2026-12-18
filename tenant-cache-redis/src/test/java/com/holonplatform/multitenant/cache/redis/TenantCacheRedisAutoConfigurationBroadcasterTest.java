package com.holonplatform.multitenant.cache.redis;

import com.holonplatform.multitenant.cache.CacheInvalidationBroadcaster;
import com.holonplatform.multitenant.cache.redis.invalidation.RedisCacheInvalidationBroadcaster;
import com.holonplatform.multitenant.cache.redis.invalidation.RedisCacheInvalidationTransport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Unit tests for the cache-invalidation broadcaster wiring in
 * {@link TenantCacheRedisAutoConfiguration}: the optional shared secret is passed through, and
 * deployments without one keep the legacy unsigned broadcaster.
 */
class TenantCacheRedisAutoConfigurationBroadcasterTest {

    @Test
    @DisplayName("a configured secret is wired into the broadcaster for HMAC signing")
    void configuredSecret_producesSignedBroadcaster() {
        RedisCacheInvalidationTransport transport = mock(RedisCacheInvalidationTransport.class);

        CacheInvalidationBroadcaster broadcaster =
                new TenantCacheRedisAutoConfiguration().cacheInvalidationBroadcaster(transport, "secret");

        assertThat(broadcaster).isInstanceOf(RedisCacheInvalidationBroadcaster.class);
        assertThat(((RedisCacheInvalidationBroadcaster) broadcaster).isSigned()).isTrue();
    }

    @Test
    @DisplayName("an absent secret keeps the legacy unsigned broadcaster working")
    void absentSecret_producesUnsignedBroadcaster() {
        RedisCacheInvalidationTransport transport = mock(RedisCacheInvalidationTransport.class);

        CacheInvalidationBroadcaster broadcaster =
                new TenantCacheRedisAutoConfiguration().cacheInvalidationBroadcaster(transport, "");

        assertThat(broadcaster).isInstanceOf(RedisCacheInvalidationBroadcaster.class);
        assertThat(((RedisCacheInvalidationBroadcaster) broadcaster).isSigned()).isFalse();
    }
}
