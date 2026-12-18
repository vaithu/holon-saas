package com.holonplatform.multitenant.cache;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Single-JVM {@link CacheInvalidationBroadcaster}: dispatches invalidation events to the
 * listeners registered in this application context and to nothing else.
 *
 * <p>This is the correct implementation when there is one application instance. In a cluster
 * it only reaches the local instance, which is why {@code tenant-cache-redis} registers a
 * Redis-backed broadcaster in its place as soon as a {@code StringRedisTemplate} bean exists.
 *
 * @since 1.1.0
 */
public class LocalCacheInvalidationBroadcaster implements CacheInvalidationBroadcaster {

	private static final Logger log = LoggerFactory.getLogger(LocalCacheInvalidationBroadcaster.class);

	private final List<CacheInvalidationListener> listeners = new CopyOnWriteArrayList<>();

	@Override
	public void publish(CacheInvalidationEvent event) {
		Objects.requireNonNull(event, "event must not be null");
		dispatch(event, null);
	}

	@Override
	public void publishPrefix(String cacheName, String keyPrefix) {
		Objects.requireNonNull(cacheName, "cacheName must not be null");
		Objects.requireNonNull(keyPrefix, "keyPrefix must not be null");
		dispatchPrefix(CacheInvalidationPrefixEvent.prefix(cacheName, keyPrefix), null);
	}

	@Override
	public void addListener(CacheInvalidationListener listener) {
		Objects.requireNonNull(listener, "listener must not be null");
		// Compare by identity: listeners are lambdas or beans, and List.contains uses equals,
		// which a lambda does not override sensibly.
		for (CacheInvalidationListener existing : listeners) {
			if (existing == listener) {
				return;
			}
		}
		listeners.add(listener);
	}

	/**
	 * Dispatches to local listeners, skipping events tagged with {@code ignoredOrigin}.
	 * Protected so the Redis-backed broadcaster can share the exact same isolation logic.
	 */
	protected void dispatch(CacheInvalidationEvent event, String ignoredOrigin) {
		if (ignoredOrigin != null && ignoredOrigin.equals(event.origin())) {
			return;
		}
		for (CacheInvalidationListener listener : listeners) {
			try {
				listener.onInvalidation(event);
			} catch (RuntimeException e) {
				log.warn("Cache invalidation listener failed for cache '{}' key '{}': {}",
						event.cacheName(), event.key(), e.getMessage(), e);
			}
		}
	}

	/**
	 * Dispatches a prefix-scoped event to local listeners, skipping the given origin.
	 */
	protected void dispatchPrefix(CacheInvalidationPrefixEvent event, String ignoredOrigin) {
		if (ignoredOrigin != null && ignoredOrigin.equals(event.origin())) {
			return;
		}
		for (CacheInvalidationListener listener : listeners) {
			try {
				listener.onPrefixInvalidation(event);
			} catch (RuntimeException e) {
				log.warn("Cache invalidation listener failed for cache '{}' prefix '{}': {}",
						event.cacheName(), event.keyPrefix(), e.getMessage(), e);
			}
		}
	}
}
