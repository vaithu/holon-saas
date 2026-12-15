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
}
