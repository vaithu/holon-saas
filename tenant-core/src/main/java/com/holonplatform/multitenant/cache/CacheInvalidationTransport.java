package com.holonplatform.multitenant.cache;

import java.util.function.Consumer;

/**
 * Low-level cluster transport used by cache-invalidation broadcasters.
 *
 * <p>Kept as a narrow two-method abstraction so the broadcast logic (encoding, origin
 * de-duplication, listener isolation) is testable against an in-memory fake — no live broker
 * is required by the test suite. The Redis implementation lives in {@code tenant-cache-redis}.
 *
 * <p>Implementations must not throw from {@link #publish(String, String)} for a transient
 * failure; the caller logs and continues.
 *
 * @since 1.1.0
 */
public interface CacheInvalidationTransport {

	/**
	 * Publishes a payload on a channel.
	 *
	 * @param channel logical channel name; never null
	 * @param payload the encoded message; never null
	 */
	void publish(String channel, String payload);

	/**
	 * Registers a handler invoked for every payload received on the channel, including
	 * payloads published by this instance if the transport echoes them.
	 *
	 * @param channel logical channel name; never null
	 * @param handler the payload handler; never null
	 */
	void subscribe(String channel, Consumer<String> handler);
}
