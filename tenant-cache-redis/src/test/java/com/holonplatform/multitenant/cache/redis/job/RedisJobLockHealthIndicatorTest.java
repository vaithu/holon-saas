package com.holonplatform.multitenant.cache.redis.job;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests for {@link RedisJobLockHealthIndicator}: the three outcomes (up, down, and a broken probe)
 * and the guarantee that it never throws.
 */
class RedisJobLockHealthIndicatorTest {

    private final StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
    private final RedisConnectionFactory factory = mock(RedisConnectionFactory.class);
    private final RedisConnection connection = mock(RedisConnection.class);
    private final RedisJobLockHealthIndicator indicator = new RedisJobLockHealthIndicator(redisTemplate);

    @Test
    @DisplayName("a successful PING reports UP and closes the borrowed connection")
    void health_upWhenRedisAnswers() {
        when(redisTemplate.getConnectionFactory()).thenReturn(factory);
        when(factory.getConnection()).thenReturn(connection);
        when(connection.ping()).thenReturn("PONG");

        var health = indicator.health();

        assertThat(health.getStatus().getCode()).isEqualTo("UP");
        assertThat(health.getDetails()).containsEntry("store", "redis");
        verify(connection).close();
    }

    @Test
    @DisplayName("a connection factory failure reports DOWN with the reason, never throws")
    void health_downWhenRedisDoesNotAnswer() {
        when(redisTemplate.getConnectionFactory()).thenReturn(factory);
        when(factory.getConnection()).thenThrow(
                new org.springframework.dao.DataAccessResourceFailureException("no route"));

        var health = indicator.health();

        assertThat(health.getStatus().getCode()).isEqualTo("DOWN");
        assertThat(health.getDetails()).containsKey("error");
    }

    @Test
    @DisplayName("no connection factory reports DOWN instead of failing the health endpoint")
    void health_downWithoutConnectionFactory() {
        when(redisTemplate.getConnectionFactory()).thenReturn(null);

        var health = indicator.health();

        assertThat(health.getStatus().getCode()).isEqualTo("DOWN");
    }
}
