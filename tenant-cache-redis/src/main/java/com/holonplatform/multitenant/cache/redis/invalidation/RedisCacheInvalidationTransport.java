package com.holonplatform.multitenant.cache.redis.invalidation;

import com.holonplatform.multitenant.cache.CacheInvalidationTransport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Redis pub/sub {@link CacheInvalidationTransport}.
 *
 * <p>Publishing is a plain {@code PUBLISH}; subscribing uses Spring Data Redis's
 * {@link RedisMessageListenerContainer}, which owns the subscriber connection and reconnects it
 * after a Redis restart. The container is started lazily on the first subscription and stopped in
 * {@link #destroy()}, so a context without subscribers opens no subscriber connection.
 *
 * <p>Handlers are registered per channel in a local map and dispatch happens through that map, so
 * a channel subscribed after the container started still receives messages (the listener is
 * attached at subscription time for exactly that reason).
 *
 * <p>Neither method throws for a transient Redis failure: a dropped invalidation leaves a cache
 * entry that its TTL will reclaim, which is strictly better than failing the write that
 * triggered it.
 *
 * @since 1.1.0
 */
public class RedisCacheInvalidationTransport implements CacheInvalidationTransport, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(RedisCacheInvalidationTransport.class);

    private final StringRedisTemplate redisTemplate;
    private final RedisMessageListenerContainer container = new RedisMessageListenerContainer();
    private final Map<String, List<Consumer<String>>> handlers = new ConcurrentHashMap<>();
    private final Object monitor = new Object();
    private boolean started;

    public RedisCacheInvalidationTransport(StringRedisTemplate redisTemplate) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
    }

    @Override
    public void publish(String channel, String payload) {
        Objects.requireNonNull(channel, "channel must not be null");
        Objects.requireNonNull(payload, "payload must not be null");
        try {
            redisTemplate.convertAndSend(channel, payload);
        } catch (RuntimeException e) {
            log.warn("Could not publish cache invalidation on '{}': {}", channel, e.getMessage());
        }
    }

    @Override
    public void subscribe(String channel, Consumer<String> handler) {
        Objects.requireNonNull(channel, "channel must not be null");
        Objects.requireNonNull(handler, "handler must not be null");
        List<Consumer<String>> channelHandlers = handlers.computeIfAbsent(channel,
                c -> new CopyOnWriteArrayList<>());
        channelHandlers.add(handler);
        attachIfNeeded(channel, channelHandlers);
    }

    private void attachIfNeeded(String channel, List<Consumer<String>> channelHandlers) {
        synchronized (monitor) {
            RedisConnectionFactory factory = redisTemplate.getConnectionFactory();
            if (factory == null) {
                log.warn("No RedisConnectionFactory available — cache invalidation messages on '{}' "
                        + "will not be received", channel);
                return;
            }
            if (channelHandlers.size() > 1 && started) {
                // The listener for this channel is already attached; adding another handler to the
                // list is enough because dispatch reads the list at message time.
                return;
            }
            try {
                container.setConnectionFactory(factory);
                container.addMessageListener((message, pattern) -> {
                    String payload = new String(message.getBody(), StandardCharsets.UTF_8);
                    for (Consumer<String> registered : channelHandlers) {
                        try {
                            registered.accept(payload);
                        } catch (RuntimeException e) {
                            log.warn("Cache invalidation handler failed on '{}': {}", channel, e.getMessage());
                        }
                    }
                }, new ChannelTopic(channel));
                if (!started) {
                    container.afterPropertiesSet();
                    container.start();
                    started = true;
                }
            } catch (RuntimeException e) {
                log.warn("Could not subscribe to Redis channel '{}': {}", channel, e.getMessage());
            }
        }
    }

    @Override
    public void destroy() {
        synchronized (monitor) {
            if (!started) {
                return;
            }
            try {
                container.stop();
                container.destroy();
            } catch (Exception e) {
                // DisposableBean.destroy() declares a checked Exception, so a RuntimeException
                // catch would not compile; stop() failures are covered by the same branch.
                log.debug("Error while stopping the Redis cache invalidation listener: {}", e.getMessage());
            } finally {
                started = false;
            }
        }
    }
}
