package com.holonplatform.multitenant.cache;

import java.util.Objects;

/**
 * A cache invalidation that evicts every entry whose key starts with {@link #keyPrefix()} from
 * {@link #cacheName()}.
 *
 * <p>Additive companion to {@link CacheInvalidationEvent}, whose public record shape cannot
 * express a prefix without breaking its canonical constructor. A tenant-wide or role-wide
 * eviction publishes this event so a sibling instance evicts only the affected tenant's entries
 * instead of clearing every tenant's cache.
 *
 * <p>Listeners or broadcasters that predate this event fall back to a whole-cache clear (see
 * {@link CacheInvalidationListener#onPrefixInvalidation(CacheInvalidationPrefixEvent)} and
 * {@link CacheInvalidationBroadcaster#publishPrefix(String, String)}), which is a safe superset:
 * no stale entry for the affected tenant can survive.
 *
 * @param cacheName the Spring cache name; never null
 * @param keyPrefix the key prefix to evict; never null
 * @param origin    identifier of the publishing instance, or {@code null} when unknown
 * @since 1.1.0
 */
public record CacheInvalidationPrefixEvent(String cacheName, String keyPrefix, String origin) {

	public CacheInvalidationPrefixEvent {
		Objects.requireNonNull(cacheName, "cacheName must not be null");
		Objects.requireNonNull(keyPrefix, "keyPrefix must not be null");
	}

	/** Evicts every entry of {@code cacheName} whose key starts with {@code keyPrefix}. */
	public static CacheInvalidationPrefixEvent prefix(String cacheName, String keyPrefix) {
		return new CacheInvalidationPrefixEvent(cacheName, keyPrefix, null);
	}

	/** Returns a copy of this event tagged with the given origin. */
	public CacheInvalidationPrefixEvent withOrigin(String origin) {
		return new CacheInvalidationPrefixEvent(cacheName, keyPrefix, origin);
	}
}
