package com.holonplatform.multitenant.cache;

import java.util.Objects;

/**
 * One cache invalidation instruction broadcast to every application instance sharing a cache.
 *
 * <p>A {@code null} {@link #key()} means "clear the whole cache" (for example after a bulk
 * import or a tenant deletion); a non-null key evicts that single entry.
 *
 * <p>{@link #origin()} identifies the instance that published the event. It exists so a
 * broadcaster whose transport echoes messages back can skip its own event — the publishing
 * instance has already dispatched it locally.
 *
 * @param cacheName the Spring cache name; never null
 * @param key       the entry key, or {@code null} to clear the cache
 * @param origin    identifier of the publishing instance, or {@code null} when unknown
 * @since 1.1.0
 */
public record CacheInvalidationEvent(String cacheName, String key, String origin) {

	public CacheInvalidationEvent {
		Objects.requireNonNull(cacheName, "cacheName must not be null");
	}

	/**
	 * Evicts a single entry from {@code cacheName}.
	 */
	public static CacheInvalidationEvent entry(String cacheName, String key) {
		Objects.requireNonNull(key, "key must not be null — use clear(cacheName) for a full clear");
		return new CacheInvalidationEvent(cacheName, key, null);
	}

	/**
	 * Clears every entry of {@code cacheName}.
	 */
	public static CacheInvalidationEvent clear(String cacheName) {
		return new CacheInvalidationEvent(cacheName, null, null);
	}

	/** Returns a copy of this event tagged with the given origin. */
	public CacheInvalidationEvent withOrigin(String origin) {
		return new CacheInvalidationEvent(cacheName, key, origin);
	}

	/** Whether this event clears the whole cache rather than a single key. */
	public boolean isClearAll() {
		return key == null;
	}
}
