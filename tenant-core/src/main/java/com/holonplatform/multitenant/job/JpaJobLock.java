package com.holonplatform.multitenant.job;

import com.holonplatform.multitenant.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * JPA-backed {@link JobLock} that coordinates {@code @Scheduled} work across application instances
 * sharing one relational database.
 *
 * <h2>How the lock is taken</h2>
 * <p>A single row per job name lives in the platform-schema {@code job_locks} table (entity
 * {@link JobLockEntity}, repository {@link JobLockRepository}). Acquiring an unlocked job is a
 * single {@code INSERT}; the primary key on {@code lock_name} is the arbiter, so two instances
 * racing on the same job get exactly one winner. Acquiring a job whose previous holder died is a
 * conditional {@code UPDATE ... WHERE lock_name = ? AND expires_at <= ?} — the {@code WHERE}
 * clause is evaluated atomically by the database, so only one of two contenders can take over an
 * expired lease. Both paths are single statements: the lock never relies on read-then-write in
 * application code.
 *
 * <h2>Fail closed</h2>
 * <p>Every persistence failure (an unreachable database, a missing table, a platform-context
 * violation) yields {@link Optional#empty()} with an ERROR log, never an optimistic handle. The
 * {@link JobLock} contract requires that: a scheduled job that cannot prove it holds the lock
 * simply skips this run.
 *
 * <h2>Platform schema</h2>
 * <p>The lock table belongs to the platform (application) schema, not to a tenant schema. Every
 * repository call is therefore wrapped in {@link TenantContext#callInPlatformScope} — it is safe
 * with the framework's {@code TenantAwareDataSource}, which routes a platform-scoped request to
 * the platform pool even when a tenant happens to be bound to the thread.
 *
 * <h2>Table creation</h2>
 * <p>This implementation issues no DDL: a deployment creates {@code job_locks} in the platform
 * schema through its own schema management (see {@link JobLockEntity} for the exact DDL). A
 * missing table makes acquisition fail closed on every run rather than let an unguarded scheduled
 * job execute on every instance. Keep {@code lock_name} a primary key — without that constraint
 * concurrent inserts can both succeed.
 *
 * <h2>Lease clock</h2>
 * <p>Expiry comparisons use the application's clock ({@link Instant#now()}). Instances sharing a
 * lock store should have NTP-synchronised clocks; the lock lease should be much longer than the
 * expected clock skew. A lease that is too short for the job's runtime lets a second instance
 * start the job while the first is still running — size it to the worst case, and check
 * {@link JobLockHandle#isHeld()} before committing slow side effects.
 *
 * @since 1.1.0
 */
public class JpaJobLock implements JobLock {

    private static final Logger log = LoggerFactory.getLogger(JpaJobLock.class);

    private final JobLockRepository repository;

    /** Identifies this instance's ownership of every lock it holds. */
    private final String ownerId = UUID.randomUUID().toString();

    /**
     * @param repository repository over the platform-schema {@code job_locks} table; must not be
     *                   null
     */
    public JpaJobLock(JobLockRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
    }

    @Override
    public boolean isDistributed() {
        return true;
    }

    @Override
    public Optional<JobLockHandle> tryAcquire(String lockName, Duration lease) {
        Objects.requireNonNull(lockName, "lockName must not be null");
        Objects.requireNonNull(lease, "lease must not be null");
        if (lease.isZero() || lease.isNegative()) {
            throw new IllegalArgumentException("lease must be positive");
        }

        Instant now = Instant.now();
        Instant expiresAt = now.plus(lease);

        try {
            if (TenantContext.callInPlatformScope(
                    () -> repository.insertLock(lockName, ownerId, now, expiresAt)) == 1) {
                log.debug("Acquired job lock '{}' (lease until {})", lockName, expiresAt);
                return Optional.of(new JpaJobLockHandle(lockName));
            }
            log.error("Inserting job lock '{}' affected no row — failing closed", lockName);
            return Optional.empty();
        } catch (DataIntegrityViolationException rowAlreadyExists) {
            // The row already exists: either another instance holds a live lease, or the previous
            // holder vanished and left an expired one behind. The conditional UPDATE below is
            // evaluated atomically by the database, so only one contender can take it over.
            try {
                if (TenantContext.callInPlatformScope(
                        () -> repository.takeOverExpired(lockName, ownerId, now, expiresAt, now)) == 1) {
                    log.warn("Took over expired job lock '{}' (lease until {})", lockName, expiresAt);
                    return Optional.of(new JpaJobLockHandle(lockName));
                }
                return Optional.empty();
            } catch (RuntimeException e) {
                log.error("Could not take over job lock '{}' — failing closed", lockName, e);
                return Optional.empty();
            }
        } catch (RuntimeException e) {
            // Fail closed: an unreachable or broken lock store means "not granted".
            log.error("Could not acquire job lock '{}' — failing closed", lockName, e);
            return Optional.empty();
        }
    }

    private final class JpaJobLockHandle implements JobLockHandle {

        private final String lockName;
        private final AtomicBoolean open = new AtomicBoolean(true);

        private JpaJobLockHandle(String lockName) {
            this.lockName = lockName;
        }

        @Override
        public boolean isHeld() {
            if (!open.get()) {
                return false;
            }
            try {
                Optional<JobLockEntity> row = TenantContext.callInPlatformScope(
                        () -> repository.findLock(lockName));
                if (row.isEmpty()) {
                    return false;
                }
                JobLockEntity entity = row.get();
                return ownerId.equals(entity.getOwnerId())
                        && entity.getExpiresAt() != null
                        && !entity.getExpiresAt().isBefore(Instant.now());
            } catch (RuntimeException e) {
                log.warn("Could not verify job lock '{}' — treating it as not held: {}",
                        lockName, e.getMessage());
                return false;
            }
        }

        @Override
        public void close() {
            if (!open.compareAndSet(true, false)) {
                return;
            }
            try {
                TenantContext.callInPlatformScope(() -> repository.deleteOwned(lockName, ownerId));
                log.debug("Released job lock '{}'", lockName);
            } catch (RuntimeException e) {
                // Releasing an already-expired lock is a no-op by contract; the lease expires
                // on its own, so only a warning is warranted here.
                log.warn("Could not release job lock '{}' (it will expire on its own): {}",
                        lockName, e.getMessage());
            }
        }
    }
}
