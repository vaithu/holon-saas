package com.holonplatform.multitenant.job;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Objects;

/**
 * JPA mapping of the platform-schema {@code job_locks} row: one row per job name, owned by the
 * instance that currently holds the lease.
 *
 * <h2>Table ownership</h2>
 * <p>The table belongs to the <strong>platform</strong> schema, never to a tenant schema — see
 * {@link JpaJobLock}'s Javadoc. Deployments create it through their own platform-schema migration;
 * the framework issues no DDL for it:
 * <pre>{@code
 * CREATE TABLE job_locks (
 *     lock_name   VARCHAR(255) NOT NULL PRIMARY KEY,
 *     owner_id    VARCHAR(255) NOT NULL,
 *     acquired_at TIMESTAMP    NOT NULL,
 *     expires_at  TIMESTAMP    NOT NULL
 * );
 * }</pre>
 * The primary key on {@code lock_name} is the cross-instance arbiter: an insert for an existing
 * job name is rejected by the database, and the conditional take-over update in
 * {@link JobLockRepository} is the only way to replace an expired owner.
 *
 * <p>The entity exists so the lock can be read and queried through the same JPA persistence unit
 * as the rest of the application (and so it is covered by the framework's startup entity-mapping
 * validation). The hot path uses a single atomic insert and a single conditional bulk update, not
 * entity state management — see {@link JobLockRepository}.
 *
 * @since 1.1.0
 */
@Entity(name = "joblock")
@Table(name = "job_locks")
public class JobLockEntity {

    /** Name of the lock table in the platform schema. */
    public static final String TABLE_NAME = "job_locks";

    @Id
    @Column(name = "lock_name", nullable = false, length = 255)
    private String lockName;

    @Column(name = "owner_id", nullable = false, length = 255)
    private String ownerId;

    @Column(name = "acquired_at", nullable = false)
    private Instant acquiredAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    /** JPA / Holon Datastore required no-arg constructor (must be public). */
    public JobLockEntity() {
    }

    public JobLockEntity(String lockName, String ownerId, Instant acquiredAt, Instant expiresAt) {
        this.lockName = Objects.requireNonNull(lockName, "lockName must not be null");
        this.ownerId = Objects.requireNonNull(ownerId, "ownerId must not be null");
        this.acquiredAt = Objects.requireNonNull(acquiredAt, "acquiredAt must not be null");
        this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt must not be null");
    }

    public String getLockName() {
        return lockName;
    }

    public void setLockName(String lockName) {
        this.lockName = lockName;
    }

    public String getOwnerId() {
        return ownerId;
    }

    public void setOwnerId(String ownerId) {
        this.ownerId = ownerId;
    }

    public Instant getAcquiredAt() {
        return acquiredAt;
    }

    public void setAcquiredAt(Instant acquiredAt) {
        this.acquiredAt = acquiredAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(Instant expiresAt) {
        this.expiresAt = expiresAt;
    }
}
