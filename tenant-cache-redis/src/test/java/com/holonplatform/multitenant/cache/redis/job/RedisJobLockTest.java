package com.holonplatform.multitenant.cache.redis.job;

import com.holonplatform.multitenant.job.JobLock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link RedisJobLock} against a mocked {@link StringRedisTemplate} — the Redis
 * behaviour is a single SET NX and a compare-and-delete script, both asserted here without a live
 * server.
 */
class RedisJobLockTest {

    private static final String LOCK = "audit.retention";

    private final StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
    private final ValueOperations<String, String> valueOps = mock(ValueOperations.class);
    private final RedisJobLock lock = new RedisJobLock(redisTemplate, "instance-1");

    private void ops() {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
    }

    @Test
    @DisplayName("a successful SET NX grants the lock and tags it with this instance")
    void tryAcquire_grantsWhenSetIfAbsentSucceeds() {
        ops();
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(Boolean.TRUE);

        Optional<JobLock.JobLockHandle> handle = lock.tryAcquire(LOCK, Duration.ofMinutes(5));

        assertThat(handle).isPresent();
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> owner = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Duration> lease = ArgumentCaptor.forClass(Duration.class);
        verify(valueOps).setIfAbsent(key.capture(), owner.capture(), lease.capture());
        assertThat(key.getValue()).isEqualTo(RedisJobLock.KEY_PREFIX + LOCK);
        assertThat(owner.getValue()).startsWith("instance-1:");
        assertThat(lease.getValue()).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    @DisplayName("SET NX returning false means another instance holds the lock")
    void tryAcquire_returnsEmptyWhenHeldElsewhere() {
        ops();
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(Boolean.FALSE);

        assertThat(lock.tryAcquire(LOCK, Duration.ofMinutes(5))).isEmpty();
    }

    @Test
    @DisplayName("an unreachable Redis fails closed instead of granting the lock")
    void tryAcquire_failsClosedOnRedisError() {
        ops();
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("down"));

        assertThat(lock.tryAcquire(LOCK, Duration.ofMinutes(5))).isEmpty();
    }

    @Test
    @DisplayName("the handle knows whether the lock is still held by this instance")
    void handle_isHeldChecksTheOwnerValue() {
        ops();
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(Boolean.TRUE);
        JobLock.JobLockHandle handle = lock.tryAcquire(LOCK, Duration.ofMinutes(5)).orElseThrow();

        ArgumentCaptor<String> owner = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(valueOps).setIfAbsent(key.capture(), owner.capture(), any(Duration.class));

        when(valueOps.get(key.getValue())).thenReturn(owner.getValue());
        assertThat(handle.isHeld()).isTrue();

        when(valueOps.get(key.getValue())).thenReturn("instance-2:someone-else");
        assertThat(handle.isHeld()).isFalse();

        when(valueOps.get(key.getValue())).thenThrow(new RuntimeException("connection lost"));
        assertThat(handle.isHeld()).isFalse();
    }

    @Test
    @DisplayName("closing releases through the compare-and-delete script and is idempotent")
    void handle_closeReleasesOnce() {
        ops();
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(Boolean.TRUE);
        JobLock.JobLockHandle handle = lock.tryAcquire(LOCK, Duration.ofMinutes(5)).orElseThrow();

        handle.close();
        handle.close();

        verify(redisTemplate, times(1))
                .execute(any(RedisScript.class), anyList(), anyString());
    }

    @Test
    @DisplayName("a release failure is swallowed: the lease expires on its own")
    void handle_closeSwallowsRedisErrors() {
        ops();
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(Boolean.TRUE);
        when(redisTemplate.execute(any(RedisScript.class), anyList(), anyString()))
                .thenThrow(new RuntimeException("connection lost"));
        JobLock.JobLockHandle handle = lock.tryAcquire(LOCK, Duration.ofMinutes(5)).orElseThrow();

        handle.close();
    }

    @Test
    @DisplayName("the Redis lock reports itself as distributed, unlike the NoOp default")
    void isDistributed() {
        assertThat(lock.isDistributed()).isTrue();
    }
}
