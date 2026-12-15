package com.holonplatform.multitenant.cache.redis.job;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.Objects;

/**
 * Actuator health indicator for the distributed job-lock store.
 *
 * <p>Registered only when {@link RedisJobLock} is the active {@code JobLock} (i.e. Redis is
 * configured), because the store the lock depends on is Redis. It answers one question: can this
 * instance reach the lock store? A {@code DOWN} here means every scheduled job using the lock is
 * currently being skipped (the lock fails closed), which is worth alerting on long before the
 * jobs go missing.
 *
 * <p>The probe is a Redis {@code PING} on a borrowed connection, closed in a {@code finally}
 * block. Every failure path — including a {@code null} connection factory, a timeout and any
 * unexpected runtime error — becomes {@code DOWN} with the failure message as detail. The method
 * never throws: an exception escaping a health indicator turns the whole health endpoint into a
 * 500 instead of reporting the one component that is broken.
 *
 * @since 1.1.0
 */
public class RedisJobLockHealthIndicator implements HealthIndicator {

    private static final Logger log = LoggerFactory.getLogger(RedisJobLockHealthIndicator.class);

    private final StringRedisTemplate redisTemplate;

    public RedisJobLockHealthIndicator(StringRedisTemplate redisTemplate) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
    }

    @Override
    public Health health() {
        try {
            RedisConnectionFactory factory = redisTemplate.getConnectionFactory();
            if (factory == null) {
                return Health.down()
                        .withDetail("store", "redis")
                        .withDetail("error", "No RedisConnectionFactory configured")
                        .build();
            }
            String pong;
            RedisConnection connection = factory.getConnection();
            try {
                pong = connection.ping();
            } finally {
                connection.close();
            }
            return Health.up()
                    .withDetail("store", "redis")
                    .withDetail("lockKeyPrefix", RedisJobLock.KEY_PREFIX)
                    .withDetail("ping", pong != null ? pong : "no response")
                    .build();
        } catch (Exception e) {
            log.debug("Redis job lock store is not reachable: {}", e.getMessage());
            return Health.down()
                    .withDetail("store", "redis")
                    .withDetail("error", e.getClass().getSimpleName() + ": " + e.getMessage())
                    .build();
        }
    }
}
