package com.holonplatform.multitenant.job;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

/**
 * Spring Data JPA repository for the platform-schema {@code job_locks} table.
 *
 * <h2>Why Spring Data JPA instead of a Holon {@code BeanDatastoreHelper}</h2>
 * <p>Acquiring the lock has to be a <em>single atomic statement</em>: either an insert that the
 * primary key rejects when the row already exists, or a conditional
 * {@code UPDATE ... WHERE lock_name = ? AND expires_at <= ?} that only one contender can win.
 * Holon's datastore maps beans onto entities and cannot express a conditional bulk update or an
 * insert that fails on a duplicate key, so those two operations are declared here as
 * {@code @Modifying @Query} statements. The entity ({@link JobLockEntity}) supplies the mapping
 * and the read path.
 *
 * <h2>Why every method has its own {@code REQUIRES_NEW} transaction</h2>
 * <p>The JDBC implementation this replaced ran every statement on an auto-commit connection, so a
 * failed insert (row already exists) rolled back nothing but itself and never marked a caller's
 * transaction rollback-only. Reproducing that property over JPA requires each call to own its
 * transaction: with the default {@code REQUIRED} propagation, an insert that violates the primary
 * key inside a caller's transaction would poison that transaction for the conditional take-over
 * that follows. {@code REQUIRES_NEW} also guarantees the connection is checked out while the
 * caller's {@code TenantContext.callInPlatformScope} marker is active, so the lock always lands in
 * the platform schema even when a tenant happens to be bound.
 *
 * @since 1.1.0
 */
public interface JobLockRepository extends JpaRepository<JobLockEntity, String> {

    /**
     * Single-statement insert of a lock row. The primary key on {@code lock_name} is the arbiter:
     * when the row already exists the database rejects the statement and Spring translates the
     * failure to a {@code DataIntegrityViolationException}.
     *
     * <p>Declared as a native query because JPQL has no {@code INSERT} statement, and as
     * {@code @Modifying} so it is executed as one statement through the shared persistence unit
     * rather than as a read-then-write through entity state.
     *
     * @return the number of inserted rows (always 1 on success)
     */
    @Modifying
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query(value = "INSERT INTO job_locks (lock_name, owner_id, acquired_at, expires_at) "
            + "VALUES (:lockName, :ownerId, :acquiredAt, :expiresAt)", nativeQuery = true)
    int insertLock(@Param("lockName") String lockName,
                   @Param("ownerId") String ownerId,
                   @Param("acquiredAt") Instant acquiredAt,
                   @Param("expiresAt") Instant expiresAt);

    /**
     * Atomically takes over a lock whose lease has expired. The {@code expiresAt <= now} predicate
     * is evaluated by the database as part of the update, so of two instances racing for the same
     * expired lease exactly one gets an affected-row count of 1 and the other of 0.
     *
     * @return 1 when the caller now owns the lock, 0 when the row is missing or still held
     */
    @Modifying
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query("UPDATE joblock j SET j.ownerId = :ownerId, j.acquiredAt = :acquiredAt, j.expiresAt = :expiresAt "
            + "WHERE j.lockName = :lockName AND j.expiresAt <= :now")
    int takeOverExpired(@Param("lockName") String lockName,
                        @Param("ownerId") String ownerId,
                        @Param("acquiredAt") Instant acquiredAt,
                        @Param("expiresAt") Instant expiresAt,
                        @Param("now") Instant now);

    /**
     * Deletes the lock row only when this instance still owns it, so a handle whose lease was
     * taken over by another instance cannot release the new owner's lock.
     *
     * @return 1 when the caller's row was deleted, 0 otherwise
     */
    @Modifying
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query("DELETE FROM joblock j WHERE j.lockName = :lockName AND j.ownerId = :ownerId")
    int deleteOwned(@Param("lockName") String lockName, @Param("ownerId") String ownerId);

    /**
     * Reads the current row for a lock so a handle can re-verify its owner and expiry.
     */
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    @Query("SELECT j FROM joblock j WHERE j.lockName = :lockName")
    Optional<JobLockEntity> findLock(@Param("lockName") String lockName);
}
