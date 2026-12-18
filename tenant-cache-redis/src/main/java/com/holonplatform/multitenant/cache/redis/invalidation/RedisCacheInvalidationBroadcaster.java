package com.holonplatform.multitenant.cache.redis.invalidation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.holonplatform.multitenant.cache.CacheInvalidationBroadcaster;
import com.holonplatform.multitenant.cache.CacheInvalidationEvent;
import com.holonplatform.multitenant.cache.CacheInvalidationPrefixEvent;
import com.holonplatform.multitenant.cache.CacheInvalidationTransport;
import com.holonplatform.multitenant.cache.LocalCacheInvalidationBroadcaster;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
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
 * <h2>Authenticity of the channel</h2>
 * <p>Redis pub/sub is unauthenticated: anyone who can publish to the channel can evict caches on
 * every instance. Supplying a shared secret ({@code holon.tenant.cache.invalidation.secret}) makes
 * every message carry an HMAC-SHA256 over (cache name, key or key prefix, origin), and turns
 * verification on with fail-closed semantics — a message with a missing or wrong signature is
 * dropped instead of applied. When no secret is configured, unsigned messages are still accepted
 * (so existing deployments keep working) and a warning is logged at startup.
 *
 * <p>The JSON mapper is deliberately tolerant of unknown properties: during a rolling deployment
 * two versions share the channel and the older one must not choke on a field it does not know.
 * A prefix event is encoded with {@code keyPrefix} and no {@code key}, so an older instance that
 * does not know the field deserialises it as a clear-all event — the safe superset.
 *
 * @since 1.1.0
 */
public class RedisCacheInvalidationBroadcaster extends LocalCacheInvalidationBroadcaster {

    private static final Logger log = LoggerFactory.getLogger(RedisCacheInvalidationBroadcaster.class);

    /** Default pub/sub channel carrying cache invalidations. */
    public static final String DEFAULT_CHANNEL = "holon:cache-invalidation";

    /** Property naming the optional shared secret for signing channel messages. */
    public static final String SECRET_PROPERTY = "holon.tenant.cache.invalidation.secret";

    private static final String TYPE_EVENT = "event";
    private static final String TYPE_PREFIX = "prefix";

    private final CacheInvalidationTransport transport;
    private final ObjectMapper objectMapper;
    private final String channel;
    private final String instanceId = UUID.randomUUID().toString();
    /** HMAC key, or {@code null} when the channel is unsigned (legacy behaviour). */
    private final byte[] signingKey;

    public RedisCacheInvalidationBroadcaster(CacheInvalidationTransport transport) {
        this(transport, DEFAULT_CHANNEL, null);
    }

    public RedisCacheInvalidationBroadcaster(CacheInvalidationTransport transport, String channel) {
        this(transport, channel, null);
    }

    /**
     * Creates a broadcaster that signs and verifies channel messages with {@code sharedSecret}.
     *
     * @param transport    the transport; must not be null
     * @param channel      the pub/sub channel; must not be null
     * @param sharedSecret HMAC secret, or {@code null}/blank to leave the channel unsigned
     */
    public RedisCacheInvalidationBroadcaster(CacheInvalidationTransport transport, String channel,
                                             String sharedSecret) {
        this.transport = Objects.requireNonNull(transport, "transport must not be null");
        this.channel = Objects.requireNonNull(channel, "channel must not be null");
        this.signingKey = normalizeSecret(sharedSecret);
        if (this.signingKey == null) {
            log.warn("Cache invalidation channel '{}' is not authenticated: any client that can "
                    + "publish to it can evict caches on every instance. Set '{}' to enable "
                    + "HMAC-SHA256 verification of invalidation messages.",
                    channel, SECRET_PROPERTY);
        }
        this.objectMapper = JsonMapper.builder()
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build();
        // Subscribe eagerly: this instance must hear evictions performed by its siblings even
        // when it never publishes one itself.
        this.transport.subscribe(this.channel, this::receive);
    }

    private static byte[] normalizeSecret(String sharedSecret) {
        if (sharedSecret == null || sharedSecret.isBlank()) {
            return null;
        }
        return sharedSecret.getBytes(StandardCharsets.UTF_8);
    }

    /** The channel this broadcaster publishes on and listens to. */
    public String getChannel() {
        return channel;
    }

    /** This instance's origin id, as written into published events. */
    public String getInstanceId() {
        return instanceId;
    }

    /** Whether this broadcaster signs and verifies messages. */
    public boolean isSigned() {
        return signingKey != null;
    }

    @Override
    public void publish(CacheInvalidationEvent event) {
        Objects.requireNonNull(event, "event must not be null");
        CacheInvalidationEvent tagged = event.origin() != null ? event : event.withOrigin(instanceId);
        // Local listeners first: they get the eviction even if the transport is down.
        dispatch(tagged, null);
        try {
            transport.publish(channel, encodeEvent(tagged));
        } catch (RuntimeException | JsonProcessingException e) {
            log.warn("Could not publish cache invalidation for '{}' key '{}': {}",
                    event.cacheName(), event.key(), e.getMessage());
        }
    }

    @Override
    public void publishPrefix(String cacheName, String keyPrefix) {
        Objects.requireNonNull(cacheName, "cacheName must not be null");
        Objects.requireNonNull(keyPrefix, "keyPrefix must not be null");
        CacheInvalidationPrefixEvent tagged =
                CacheInvalidationPrefixEvent.prefix(cacheName, keyPrefix).withOrigin(instanceId);
        dispatchPrefix(tagged, null);
        try {
            transport.publish(channel, encodePrefix(tagged));
        } catch (RuntimeException | JsonProcessingException e) {
            log.warn("Could not publish prefix cache invalidation for '{}' prefix '{}': {}",
                    cacheName, keyPrefix, e.getMessage());
        }
    }

    private String encodeEvent(CacheInvalidationEvent event) throws JsonProcessingException {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("cacheName", event.cacheName());
        putNullable(node, "key", event.key());
        putNullable(node, "origin", event.origin());
        addSignature(node, TYPE_EVENT, event.cacheName(), event.key(), event.origin());
        return objectMapper.writeValueAsString(node);
    }

    private String encodePrefix(CacheInvalidationPrefixEvent event) throws JsonProcessingException {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("cacheName", event.cacheName());
        node.put("keyPrefix", event.keyPrefix());
        putNullable(node, "origin", event.origin());
        addSignature(node, TYPE_PREFIX, event.cacheName(), event.keyPrefix(), event.origin());
        return objectMapper.writeValueAsString(node);
    }

    private static void putNullable(ObjectNode node, String field, String value) {
        if (value == null) {
            node.putNull(field);
        } else {
            node.put(field, value);
        }
    }

    private void addSignature(ObjectNode node, String type, String cacheName, String keyOrPrefix,
                              String origin) {
        if (signingKey == null) {
            return;
        }
        node.put("signature", Base64.getEncoder().encodeToString(
                signBytes(type, cacheName, keyOrPrefix, origin)));
    }

    private byte[] signBytes(String type, String cacheName, String keyOrPrefix, String origin) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(signingKey, "HmacSHA256"));
            return mac.doFinal(canonical(type, cacheName, keyOrPrefix, origin)
                    .getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is not available", e);
        }
    }

    /**
     * Length-prefixed canonical encoding. The event type is included so a signature for a
     * prefix event cannot be replayed as an entry event (or vice versa), and the length prefixes
     * prevent field-boundary ambiguity.
     */
    private static String canonical(String type, String cacheName, String keyOrPrefix, String origin) {
        StringBuilder sb = new StringBuilder();
        sb.append(type).append('\n');
        appendField(sb, cacheName);
        appendField(sb, keyOrPrefix);
        appendField(sb, origin);
        return sb.toString();
    }

    private static void appendField(StringBuilder sb, String value) {
        if (value == null) {
            sb.append("null;");
        } else {
            sb.append("len=").append(value.length()).append(':').append(value).append(';');
        }
    }

    private void receive(String payload) {
        try {
            JsonNode node = objectMapper.readTree(payload);
            if (node == null || !node.isObject()) {
                log.warn("Ignoring malformed cache invalidation message on '{}': not a JSON object",
                        channel);
                return;
            }
            JsonNode cacheNameNode = node.get("cacheName");
            if (cacheNameNode == null || !cacheNameNode.isTextual()) {
                log.warn("Ignoring malformed cache invalidation message on '{}': missing cacheName",
                        channel);
                return;
            }
            String cacheName = cacheNameNode.asText();

            JsonNode keyPrefixNode = node.get("keyPrefix");
            JsonNode keyNode = node.get("key");
            boolean prefix = keyPrefixNode != null && !keyPrefixNode.isNull();
            if (prefix && keyNode != null && !keyNode.isNull()) {
                log.warn("Ignoring malformed cache invalidation message on '{}': both key and "
                        + "keyPrefix are set", channel);
                return;
            }
            String key = prefix ? null : textOrNull(keyNode);
            String keyPrefix = prefix ? textOrNull(keyPrefixNode) : null;
            if (prefix && (keyPrefix == null || keyPrefix.isEmpty())) {
                log.warn("Ignoring malformed prefix cache invalidation message on '{}': empty "
                        + "keyPrefix", channel);
                return;
            }
            String origin = textOrNull(node.get("origin"));
            String type = prefix ? TYPE_PREFIX : TYPE_EVENT;
            String target = prefix ? keyPrefix : key;

            if (signingKey != null && !verify(node, type, cacheName, target, origin)) {
                return;
            }

            if (prefix) {
                dispatchPrefix(new CacheInvalidationPrefixEvent(cacheName, keyPrefix, origin),
                        instanceId);
            } else {
                dispatch(new CacheInvalidationEvent(cacheName, key, origin), instanceId);
            }
        } catch (Exception e) {
            log.warn("Ignoring malformed cache invalidation message on '{}': {}", channel,
                    e.getMessage());
        }
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw new IllegalArgumentException("expected a string field");
        }
        return node.asText();
    }

    /**
     * Verifies the HMAC signature of a received message. Fail closed: a missing, malformed or
     * mismatching signature is rejected and the event is never dispatched.
     */
    private boolean verify(JsonNode node, String type, String cacheName, String keyOrPrefix,
                           String origin) {
        String presented;
        try {
            presented = textOrNull(node.get("signature"));
        } catch (IllegalArgumentException e) {
            presented = null;
        }
        if (presented == null || presented.isEmpty()) {
            log.warn("Rejecting unsigned cache invalidation for '{}' on '{}': '{}' is configured, "
                    + "so only signed messages are accepted",
                    cacheName, channel, SECRET_PROPERTY);
            return false;
        }
        byte[] presentedBytes;
        try {
            presentedBytes = Base64.getDecoder().decode(presented);
        } catch (IllegalArgumentException e) {
            log.warn("Rejecting cache invalidation for '{}' on '{}': malformed signature",
                    cacheName, channel);
            return false;
        }
        byte[] expected = signBytes(type, cacheName, keyOrPrefix, origin);
        if (!MessageDigest.isEqual(expected, presentedBytes)) {
            log.warn("Rejecting cache invalidation for '{}' on '{}': signature mismatch",
                    cacheName, channel);
            return false;
        }
        return true;
    }
}
