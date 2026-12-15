package com.holonplatform.multitenant.cache.redis.invalidation;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.holonplatform.multitenant.cache.CacheInvalidationBroadcaster;
import com.holonplatform.multitenant.cache.CacheInvalidationEvent;
import com.holonplatform.multitenant.cache.CacheInvalidationTransport;
import com.holonplatform.multitenant.cache.LocalCacheInvalidationBroadcaster;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.util.UUID;

/**
 * {@link CacheInvalidationBroadcaster} that fans an eviction out to every application instance
 * through a {@link CacheInvalidationTransport} (Redis pub/sub in production).
 *
 * <p>Extends {@link LocalCacheInvalidationBroadcaster} to reuse its listener bookkeeping and its
 * exception isolation: a listener that throws must not stop the remaining listeners or the
 * business write that published the event.
 *
 * <h2>Exactly-once local delivery</h2>
 * <p>Every event is tagged with this instance's origin id. {@link #publish} dispatches to the
 * local listeners immediately and then publishes the tagged event to the transport; the message
 * the transport echoes back to this instance carries the same origin and is dropped by
 * {@code dispatch(event, instanceId)}. Remote instances see a different origin and deliver it.
 * Redis pub/sub is at-most-once by design — a lost message leaves a stale entry, bounded by the
 * cache's TTL, which is the documented contract of {@link CacheInvalidationBroadcaster}.
 *
 * <p>The JSON mapper is deliberately tolerant of unknown properties: during a rolling deployment
 * two versions share the channel and the older one must not choke on a field it does not know.
 *
 * @since 1.1.0
 */
public class RedisCacheInvalidationBroadcaster extends LocalCacheInvalidationBroadcaster {

    private static final Logger log = LoggerFactory.getLogger(RedisCacheInvalidationBroadcaster.class);

    /** Default pub/sub channel carrying cache invalidations. */
    public static final String DEFAULT_CHANNEL = "holon:cache-invalidation";

    private final CacheInvalidationTransport transport;
    private final ObjectMapper objectMapper;
    private final String channel;
    private final String instanceId = UUID.randomUUID().toString();

    public RedisCacheInvalidationBroadcaster(CacheInvalidationTransport transport) {
        this(transport, DEFAULT_CHANNEL);
    }

    public RedisCacheInvalidationBroadcaster(CacheInvalidationTransport transport, String channel) {
        this.transport = Objects.requireNonNull(transport, "transport must not be null");
        this.channel = Objects.requireNonNull(channel, "channel must not be null");
        this.objectMapper = JsonMapper.builder()
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build();
        // Subscribe eagerly: this instance must hear evictions performed by its siblings even
        // when it never publishes one itself.
        this.transport.subscribe(this.channel, this::receive);
    }

    /** The channel this broadcaster publishes on and listens to. */
    public String getChannel() {
        return channel;
    }

    /** This instance's origin id, as written into published events. */
    public String getInstanceId() {
        return instanceId;
    }

    @Override
    public void publish(CacheInvalidationEvent event) {
        Objects.requireNonNull(event, "event must not be null");
        CacheInvalidationEvent tagged = event.origin() != null ? event : event.withOrigin(instanceId);
        // Local listeners first: they get the eviction even if the transport is down.
        dispatch(tagged, null);
        try {
            transport.publish(channel, objectMapper.writeValueAsString(tagged));
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException e) {
            log.warn("Could not publish cache invalidation for '{}' key '{}': {}",
                    event.cacheName(), event.key(), e.getMessage());
        }
    }

    private void receive(String payload) {
        try {
            CacheInvalidationEvent event = objectMapper.readValue(payload, CacheInvalidationEvent.class);
            // Our own event is already applied locally; only siblings' events are dispatched.
            dispatch(event, instanceId);
        } catch (Exception e) {
            log.warn("Ignoring malformed cache invalidation message on '{}': {}", channel, e.getMessage());
        }
    }
}
