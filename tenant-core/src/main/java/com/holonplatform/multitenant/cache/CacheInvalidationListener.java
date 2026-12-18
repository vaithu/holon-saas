package com.holonplatform.multitenant.cache;

/**
 * Consumer of cluster-wide {@link CacheInvalidationEvent}s.
 *
 * <p>Listeners are invoked synchronously by the broadcaster on the publishing thread (for the
 * publishing instance) or on the transport's callback thread (for remote instances). An
 * exception thrown by a listener must be caught, logged and never propagated into the
 * broadcaster — one broken listener cannot be allowed to block invalidation for the others.
 *
 * @since 1.1.0
 */
@FunctionalInterface
public interface CacheInvalidationListener {

	/**
	 * Applies an invalidation event.
	 *
	 * @param event the event; never null
	 */
	void onInvalidation(CacheInvalidationEvent event);

	/**
	 * Applies a prefix-scoped invalidation event.
	 *
	 * <p>The default implementation degrades to a whole-cache clear: a listener written before
	 * prefix events existed cannot evict a subset, and clearing everything is the only fallback
	 * that guarantees no stale entry for the affected tenant survives.
	 *
	 * @param event the prefix event; never null
	 */
	default void onPrefixInvalidation(CacheInvalidationPrefixEvent event) {
		onInvalidation(new CacheInvalidationEvent(event.cacheName(), null, event.origin()));
	}
}
