package com.holonplatform.multitenant.cache.redis.job;

import com.holonplatform.multitenant.job.JobLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Redis-backed {@link JobLock}, shared across every application instance.
 *
 * <h2>How acquisition works</h2>
 * <p>Acquiring is a single atomic {@code SET key owner NX PX <lease>}
 * ({@link StringRedisTemplate#opsForValue()} + {@code setIfAbsent(key, owner, lease)}): either
 * this instance becomes the owner or it is told somebody else is. There is no separate
 * read-then-write step, so two instances racing for the same lock cannot both win.
 *
 * <p>Lease expiry needs no takeover protocol here, unlike the JDBC implementation: Redis expires
 * the key itself once the lease elapses, and the next {@code SET NX} succeeds. That is why this
 * implementation never issues an {@code UPDATE ... WHERE expires_at <= now}.
 *
 * <p>The owner value is {@code <instanceId>:<random>} rather than just the instance id, so a
 * re-entrant acquisition by the same JVM after a lease expired cannot mistake the previous
 * handle for the current one. Release is a compare-and-delete Lua script: it only deletes the
 * key when it still holds this handle's owner value, so a handle whose lease already expired and
 * was taken over by another instance cannot delete the new owner's lock.
 *
 * <h2>Fail closed</h2>
 * <p>Any error talking to Redis makes {@link #tryAcquire} return {@link Optional#empty()} —
 * "not granted" — and {@link JobLockHandle#isHeld()} return {@code false}. A job that cannot
 * prove it holds the lock must not run; the scheduler simply tries again on its next tick.
 *
 * @since 1.1.0
 */
public class RedisJobLock implements JobLock {

    private static final Logger log = LoggerFactory.getLogger(RedisJobLock.class);

    /** Key prefix for lock keys, so locks are grouped and cannot collide with cache keys. */
    public static final String KEY_PREFIX = "holon:joblock:";

    /**
     * Releases the key only when it still belongs to us. A plain {@code DEL} would let an
     * expired-and-taken-over handle delete the new owner's lock.
     */
    private static final RedisScript<Long> RELEASE_IF_OWNER = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redisTemplate;
    private final String instanceId;

    public RedisJobLock(StringRedisTemplate redisTemplate) {
        this(redisTemplate, UUID.randomUUID().toString());
    }

    /**
     * @param redisTemplate the Redis client; must not be null
     * @param instanceId    a stable identifier for this JVM, used as the owner prefix
     */
    public RedisJobLock(StringRedisTemplate redisTemplate, String instanceId) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.instanceId = Objects.requireNonNull(instanceId, "instanceId must not be null");
    }

    @Override
    public boolean isDistributed() {
        return true;
    }

    @Override
    public Optional<JobLockHandle> tryAcquire(String lockName, Duration lease) {
        if (lockName == null || lockName.isBlank()) {
            throw new IllegalArgumentException("lockName must not be blank");
        }
        if (lease == null || lease.isZero() || lease.isNegative()) {
            throw new IllegalArgumentException("lease must be positive");
        }
        String key = redisKey(lockName);
        String owner = instanceId + ':' + UUID.randomUUID();
        try {
            Boolean acquired = redisTemplate.opsForValue().setIfAbsent(key, owner, lease);
            if (Boolean.TRUE.equals(acquired)) {
                log.debug("Acquired Redis job lock '{}' (lease {})", lockName, lease);
                return Optional.of(new RedisJobLockHandle(lockName, key, owner));
            }
            log.debug("Redis job lock '{}' is held by another instance", lockName);
            return Optional.empty();
        } catch (RuntimeException e) {
            // Fail closed: unreachable Redis means "not granted".
            log.error("Could not acquire Redis job lock '{}' — failing closed", lockName, e);
            return Optional.empty();
        }
    }

    private static String redisKey(String lockName) {
        return KEY_PREFIX + lockName;
    }

    private final class RedisJobLockHandle implements JobLockHandle {

        private final String lockName;
        private final String key;
        private final String owner;
        private final AtomicBoolean open = new AtomicBoolean(true);

        RedisJobLockHandle(String lockName, String key, String owner) {
            this.lockName = lockName;
            this.key = key;
            this.owner = owner;
        }

        @Override
        public boolean isHeld() {
            try {
                String current = redisTemplate.opsForValue().get(key);
                return owner.equals(current);
            } catch (RuntimeException e) {
                // Cannot prove we still hold it → treat as lost.
                log.warn("Could not verify Redis job lock '{}': {}", lockName, e.getMessage());
                return false;
            }
        }

        @Override
        public void close() {
            if (!open.compareAndSet(true, false)) {
                return;
            }
            try {
                redisTemplate.execute(RELEASE_IF_OWNER, List.of(key), owner);
                log.debug("Released Redis job lock '{}'", lockName);
            } catch (RuntimeException e) {
                // The lease expires on its own, so a failed release only delays the next run.
                log.warn("Could not release Redis job lock '{}' — it will expire with its lease: {}",
                        lockName, e.getMessage());
            }
        }
    }
}
