package com.holonplatform.multitenant.cache.redis.invalidation;

import com.holonplatform.multitenant.cache.CacheInvalidationEvent;
import com.holonplatform.multitenant.cache.CacheInvalidationTransport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Tests for {@link RedisCacheInvalidationBroadcaster} over an in-memory fake transport: the
 * fan-out to siblings, the origin de-duplication and the tolerance for garbage on the channel.
 */
class RedisCacheInvalidationBroadcasterTest {

    /** In-memory stand-in for Redis pub/sub: one set of subscribers per channel. */
    static final class FakeTransport implements CacheInvalidationTransport {
        final Map<String, List<Consumer<String>>> subscribers = new ConcurrentHashMap<>();
        final List<String> published = new CopyOnWriteArrayList<>();

        @Override
        public void publish(String channel, String payload) {
            published.add(payload);
            subscribers.getOrDefault(channel, List.of()).forEach(h -> h.accept(payload));
        }

        @Override
        public void subscribe(String channel, Consumer<String> handler) {
            subscribers.computeIfAbsent(channel, c -> new CopyOnWriteArrayList<>()).add(handler);
        }

        void deliverGarbage(String channel, String payload) {
            subscribers.getOrDefault(channel, List.of()).forEach(h -> h.accept(payload));
        }
    }

    @Test
    @DisplayName("an eviction published on one instance reaches the listeners of the other")
    void publish_fansOutToSiblingsButNotBackToSelf() {
        FakeTransport transport = new FakeTransport();
        RedisCacheInvalidationBroadcaster publisher = new RedisCacheInvalidationBroadcaster(transport);
        RedisCacheInvalidationBroadcaster sibling = new RedisCacheInvalidationBroadcaster(transport);

        List<CacheInvalidationEvent> publisherEvents = new ArrayList<>();
        List<CacheInvalidationEvent> siblingEvents = new ArrayList<>();
        publisher.addListener(publisherEvents::add);
        sibling.addListener(siblingEvents::add);

        publisher.publish(CacheInvalidationEvent.entry("tenantDetails", "acme"));

        // Local listeners see it exactly once (the transport echo carries this instance's origin
        // and is dropped), and the sibling sees it once.
        assertThat(publisherEvents).hasSize(1);
        assertThat(publisherEvents.get(0).cacheName()).isEqualTo("tenantDetails");
        assertThat(publisherEvents.get(0).key()).isEqualTo("acme");
        assertThat(siblingEvents).hasSize(1);
        assertThat(siblingEvents.get(0).key()).isEqualTo("acme");
    }

    @Test
    @DisplayName("a clear-all event keeps its null key across the wire")
    void publish_clearEventRoundTrips() {
        FakeTransport transport = new FakeTransport();
        RedisCacheInvalidationBroadcaster publisher = new RedisCacheInvalidationBroadcaster(transport);
        RedisCacheInvalidationBroadcaster sibling = new RedisCacheInvalidationBroadcaster(transport);
        List<CacheInvalidationEvent> siblingEvents = new ArrayList<>();
        sibling.addListener(siblingEvents::add);

        publisher.publish(CacheInvalidationEvent.clear("tenantDetails"));

        assertThat(siblingEvents).hasSize(1);
        assertThat(siblingEvents.get(0).isClearAll()).isTrue();
    }

    @Test
    @DisplayName("a malformed message on the channel is logged and ignored")
    void receive_malformedPayloadIsIgnored() {
        FakeTransport transport = new FakeTransport();
        RedisCacheInvalidationBroadcaster broadcaster = new RedisCacheInvalidationBroadcaster(transport);
        List<CacheInvalidationEvent> events = new ArrayList<>();
        broadcaster.addListener(events::add);

        assertThatCode(() -> transport.deliverGarbage(
                RedisCacheInvalidationBroadcaster.DEFAULT_CHANNEL, "not-json"))
                .doesNotThrowAnyException();
        assertThat(events).isEmpty();
    }

    @Test
    @DisplayName("a throwing listener does not stop the other listeners or the publish")
    void publish_listenerFailureIsIsolated() {
        FakeTransport transport = new FakeTransport();
        RedisCacheInvalidationBroadcaster broadcaster = new RedisCacheInvalidationBroadcaster(transport);
        List<CacheInvalidationEvent> events = new ArrayList<>();
        broadcaster.addListener(e -> {
            throw new IllegalStateException("listener bug");
        });
        broadcaster.addListener(events::add);

        assertThatCode(() -> broadcaster.publish(CacheInvalidationEvent.entry("tenantDetails", "acme")))
                .doesNotThrowAnyException();
        assertThat(events).hasSize(1);
    }

    @Test
    @DisplayName("a transport that cannot publish does not fail the caller")
    void publish_transportFailureIsSwallowed() {
        CacheInvalidationTransport failing = new CacheInvalidationTransport() {
            @Override public void publish(String channel, String payload) {
                throw new IllegalStateException("broker down");
            }
            @Override public void subscribe(String channel, Consumer<String> handler) {
                // no delivery
            }
        };
        RedisCacheInvalidationBroadcaster broadcaster = new RedisCacheInvalidationBroadcaster(failing);
        List<CacheInvalidationEvent> events = new ArrayList<>();
        broadcaster.addListener(events::add);

        assertThatCode(() -> broadcaster.publish(CacheInvalidationEvent.entry("tenantDetails", "acme")))
                .doesNotThrowAnyException();
        assertThat(events).hasSize(1);
    }
}
