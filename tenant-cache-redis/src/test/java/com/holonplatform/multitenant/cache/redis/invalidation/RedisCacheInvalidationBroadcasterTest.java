package com.holonplatform.multitenant.cache.redis.invalidation;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.holonplatform.multitenant.cache.CacheInvalidationEvent;
import com.holonplatform.multitenant.cache.CacheInvalidationListener;
import com.holonplatform.multitenant.cache.CacheInvalidationPrefixEvent;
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
    @DisplayName("a prefix event reaches the sibling and evicts without a full clear")
    void publishPrefix_fansOutToSiblings() {
        FakeTransport transport = new FakeTransport();
        RedisCacheInvalidationBroadcaster publisher = new RedisCacheInvalidationBroadcaster(transport);
        RedisCacheInvalidationBroadcaster sibling = new RedisCacheInvalidationBroadcaster(transport);
        RecordingListener local = new RecordingListener();
        RecordingListener remote = new RecordingListener();
        publisher.addListener(local);
        sibling.addListener(remote);

        publisher.publishPrefix("tenantUserResolution", "acme|");

        assertThat(local.prefixEvents).hasSize(1);
        assertThat(remote.prefixEvents).hasSize(1);
        assertThat(remote.prefixEvents.get(0).cacheName()).isEqualTo("tenantUserResolution");
        assertThat(remote.prefixEvents.get(0).keyPrefix()).isEqualTo("acme|");
        assertThat(remote.prefixEvents.get(0).origin()).isEqualTo(publisher.getInstanceId());
        assertThat(remote.events).isEmpty();
    }

    @Test
    @DisplayName("a listener that only handles entry events receives a clear fallback for a prefix event")
    void publishPrefix_legacyListenerDegradesToClear() {
        FakeTransport transport = new FakeTransport();
        RedisCacheInvalidationBroadcaster publisher = new RedisCacheInvalidationBroadcaster(transport);
        RedisCacheInvalidationBroadcaster sibling = new RedisCacheInvalidationBroadcaster(transport);
        List<CacheInvalidationEvent> legacyEvents = new ArrayList<>();
        sibling.addListener(legacyEvents::add);

        publisher.publishPrefix("tenantUserResolution", "acme|");

        assertThat(legacyEvents).hasSize(1);
        assertThat(legacyEvents.get(0).isClearAll()).isTrue();
        assertThat(legacyEvents.get(0).cacheName()).isEqualTo("tenantUserResolution");
    }

    @Test
    @DisplayName("an older instance without prefix support reads a prefix payload as clear-all")
    void prefixPayload_isSafeForOlderInstances() throws Exception {
        FakeTransport transport = new FakeTransport();
        RedisCacheInvalidationBroadcaster publisher = new RedisCacheInvalidationBroadcaster(transport);

        publisher.publishPrefix("tenantUserResolution", "acme|");

        ObjectMapper legacyMapper = JsonMapper.builder()
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build();
        CacheInvalidationEvent legacyView = legacyMapper.readValue(
                transport.published.get(0), CacheInvalidationEvent.class);
        assertThat(legacyView.isClearAll())
                .as("an older instance must not keep stale entries it cannot prefix-evict")
                .isTrue();
        assertThat(legacyView.cacheName()).isEqualTo("tenantUserResolution");
    }

    @Test
    @DisplayName("signed entry and prefix events verify and round-trip across instances")
    void signedEvents_roundTripWithSharedSecret() {
        String secret = "shared-secret-value";
        FakeTransport transport = new FakeTransport();
        RedisCacheInvalidationBroadcaster publisher = new RedisCacheInvalidationBroadcaster(
                transport, RedisCacheInvalidationBroadcaster.DEFAULT_CHANNEL, secret);
        RedisCacheInvalidationBroadcaster sibling = new RedisCacheInvalidationBroadcaster(
                transport, RedisCacheInvalidationBroadcaster.DEFAULT_CHANNEL, secret);
        RecordingListener remote = new RecordingListener();
        sibling.addListener(remote);

        assertThat(publisher.isSigned()).isTrue();
        publisher.publish(CacheInvalidationEvent.entry("tenantDetails", "acme"));
        publisher.publish(CacheInvalidationEvent.clear("tenantDetails"));
        publisher.publishPrefix("tenantUserResolution", "acme|");

        assertThat(remote.events).hasSize(2);
        assertThat(remote.events.get(0).key()).isEqualTo("acme");
        assertThat(remote.events.get(1).isClearAll()).isTrue();
        assertThat(remote.prefixEvents).hasSize(1);
        assertThat(remote.prefixEvents.get(0).keyPrefix()).isEqualTo("acme|");
    }

    @Test
    @DisplayName("unsigned messages are rejected when a secret is configured")
    void unsignedMessages_areRejectedWhenSecretConfigured() {
        FakeTransport transport = new FakeTransport();
        RedisCacheInvalidationBroadcaster unsigned = new RedisCacheInvalidationBroadcaster(transport);
        RedisCacheInvalidationBroadcaster guarded = new RedisCacheInvalidationBroadcaster(
                transport, RedisCacheInvalidationBroadcaster.DEFAULT_CHANNEL, "secret");
        RecordingListener guardedEvents = new RecordingListener();
        guarded.addListener(guardedEvents);

        unsigned.publish(CacheInvalidationEvent.entry("tenantDetails", "acme"));
        unsigned.publishPrefix("tenantUserResolution", "acme|");

        assertThat(guardedEvents.events).isEmpty();
        assertThat(guardedEvents.prefixEvents).isEmpty();
    }

    @Test
    @DisplayName("messages signed with a different secret are rejected")
    void wrongSecret_isRejected() {
        FakeTransport transport = new FakeTransport();
        RedisCacheInvalidationBroadcaster publisher = new RedisCacheInvalidationBroadcaster(
                transport, RedisCacheInvalidationBroadcaster.DEFAULT_CHANNEL, "secret-a");
        RedisCacheInvalidationBroadcaster sibling = new RedisCacheInvalidationBroadcaster(
                transport, RedisCacheInvalidationBroadcaster.DEFAULT_CHANNEL, "secret-b");
        RecordingListener remote = new RecordingListener();
        sibling.addListener(remote);

        publisher.publish(CacheInvalidationEvent.entry("tenantDetails", "acme"));
        publisher.publishPrefix("tenantUserResolution", "acme|");

        assertThat(remote.events).isEmpty();
        assertThat(remote.prefixEvents).isEmpty();
    }

    @Test
    @DisplayName("tampering with a signed entry key or key prefix is rejected")
    void tamperedPayload_isRejected() {
        String secret = "shared-secret-value";
        FakeTransport transport = new FakeTransport();
        RedisCacheInvalidationBroadcaster publisher = new RedisCacheInvalidationBroadcaster(
                transport, RedisCacheInvalidationBroadcaster.DEFAULT_CHANNEL, secret);
        RedisCacheInvalidationBroadcaster sibling = new RedisCacheInvalidationBroadcaster(
                transport, RedisCacheInvalidationBroadcaster.DEFAULT_CHANNEL, secret);
        RecordingListener remote = new RecordingListener();
        sibling.addListener(remote);

        publisher.publish(CacheInvalidationEvent.entry("tenantDetails", "acme"));
        remote.events.clear();
        String entryPayload = transport.published.get(0);
        assertThat(entryPayload).contains("\"key\":\"acme\"");
        transport.deliverGarbage(RedisCacheInvalidationBroadcaster.DEFAULT_CHANNEL,
                entryPayload.replace("\"key\":\"acme\"", "\"key\":\"globex\""));
        assertThat(remote.events).isEmpty();

        publisher.publishPrefix("tenantUserResolution", "acme|");
        remote.prefixEvents.clear();
        String prefixPayload = transport.published.get(1);
        assertThat(prefixPayload).contains("\"keyPrefix\":\"acme|\"");
        transport.deliverGarbage(RedisCacheInvalidationBroadcaster.DEFAULT_CHANNEL,
                prefixPayload.replace("\"keyPrefix\":\"acme|\"",
                        "\"keyPrefix\":\"umbrella|\""));
        assertThat(remote.prefixEvents).isEmpty();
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

    /** Records both entry and prefix events delivered to a listener. */
    static final class RecordingListener implements CacheInvalidationListener {
        final List<CacheInvalidationEvent> events = new CopyOnWriteArrayList<>();
        final List<CacheInvalidationPrefixEvent> prefixEvents = new CopyOnWriteArrayList<>();

        @Override
        public void onInvalidation(CacheInvalidationEvent event) {
            events.add(event);
        }

        @Override
        public void onPrefixInvalidation(CacheInvalidationPrefixEvent event) {
            prefixEvents.add(event);
        }
    }
}
