package com.holonplatform.multitenant.cache;

/**
 * Publish/subscribe channel for cache invalidations that must reach every application
 * instance, not just the one that performed the write.
 *
 * <p>Other modules (tenant details, quota usage caches, settings) depend on this interface
 * rather than on Redis directly, so a single-JVM deployment gets the local implementation from
 * {@link CacheInvalidationAutoConfiguration} while a cluster gets the Redis-backed one from
 * {@code tenant-cache-redis}. Modules that never publish still register a listener to keep
 * their own cache coherent when a sibling instance evicts an entry.
 *
 * <p>Implementations must never throw from {@link #publish(CacheInvalidationEvent)} or
 * {@link #addListener(CacheInvalidationListener)} when the backing transport is unreachable:
 * a stale cache is preferable to failing the business write that triggered the eviction.
 * Delivery is best-effort and must not be relied on for correctness — caches still carry a
 * TTL as the ultimate bound on staleness.
 *
 * @since 1.1.0
 */
public interface CacheInvalidationBroadcaster {

	/**
	 * Publishes an invalidation to every instance (including this one). Implementations deliver
	 * to local listeners immediately, and to remote instances through the configured transport.
	 *
	 * @param event the invalidation event; must not be null
	 */
	void publish(CacheInvalidationEvent event);

	/**
	 * Publishes a prefix-scoped invalidation to every instance: entries of {@code cacheName}
	 * whose key starts with {@code keyPrefix} are evicted, leaving other tenants' entries alone.
	 *
	 * <p>The default implementation degrades to {@link CacheInvalidationEvent#clear(String)} so
	 * a custom broadcaster that has not been updated still evicts the affected entries (as a
	 * safe superset). Implementations that can express the prefix override this method.
	 *
	 * @param cacheName the Spring cache name; must not be null
	 * @param keyPrefix the key prefix to evict; must not be null
	 */
	default void publishPrefix(String cacheName, String keyPrefix) {
		publish(CacheInvalidationEvent.clear(cacheName));
	}

	/**
	 * Registers a listener for invalidations from any instance. Idempotent per listener
	 * instance: registering the same listener twice must not double-dispatch to it.
	 *
	 * @param listener the listener; must not be null
	 */
	void addListener(CacheInvalidationListener listener);
}
