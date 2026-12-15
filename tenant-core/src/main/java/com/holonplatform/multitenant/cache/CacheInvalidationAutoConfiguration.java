package com.holonplatform.multitenant.cache;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * Registers the default single-JVM {@link CacheInvalidationBroadcaster}.
 *
 * <p>Runs after {@code tenant-cache-redis}'s cache-invalidation auto-configuration (which
 * declares an explicit ordering against this class), so a Redis-backed broadcaster wins
 * whenever Redis is configured — the same "distributed implementation replaces the local
 * default" rule used for rate limiting and job locking.
 *
 * @since 1.1.0
 */
@AutoConfiguration
public class CacheInvalidationAutoConfiguration {

	@Bean
	@ConditionalOnMissingBean(CacheInvalidationBroadcaster.class)
	public CacheInvalidationBroadcaster localCacheInvalidationBroadcaster() {
		return new LocalCacheInvalidationBroadcaster();
	}
}
