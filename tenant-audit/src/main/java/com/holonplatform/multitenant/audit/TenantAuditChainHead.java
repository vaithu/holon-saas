package com.holonplatform.multitenant.audit;

import com.holonplatform.multitenant.PlatformSchema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import org.springframework.data.domain.Persistable;

import java.time.Instant;
import java.util.Objects;

/**
 * Per-tenant chain head for the audit hash chain.
 *
 * <p>One row per tenant holding the {@code entryHash} of the most recently written audit entry.
 * Writers lock this row with a pessimistic write lock for the duration of the transaction that
 * inserts the entry, so the read-compute-insert-advance sequence is serialised per tenant and the
 * chain cannot fork when several instances write audit rows for the same tenant concurrently.
 *
 * <p>The row is created lazily on first use, seeded from the newest already-hashed
 * {@link AuditEntry} so a tenant that existed before the chain head was introduced continues its
 * existing chain instead of restarting at {@link AuditHashChain#GENESIS}.
 *
 * <p>Implements Spring Data's {@link Persistable} on purpose: a freshly constructed head must be
 * persisted with {@code persist} (an INSERT), not {@code merge}. Two writers racing to create the
 * head must collide on the primary key — a {@code merge} would silently turn the loser's create
 * into an UPDATE of the winner's row, overwriting a head another transaction already advanced.
 *
 * <p>The table DDL lives in {@code V2__platform_operator_tables.sql} in {@code tenant-core}
 * ({@code CREATE TABLE IF NOT EXISTS tenant_audit_chain_head}): like {@code audit_entries}, the
 * chain head is operator data and is created once in the platform schema.
 *
 * @since 1.2.0
 */
@Entity(name = "tenantauditchainhead")
@Table(name = "tenant_audit_chain_head", schema = PlatformSchema.MARKER)
public class TenantAuditChainHead implements Persistable<String> {

    @Id
    @Column(name = "tenant_id", nullable = false, length = 255)
    private String tenantId;

    @Column(name = "last_entry_hash", nullable = false, length = 64)
    private String lastEntryHash;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /**
     * Spring Data's transient newness flag. Not a column: JPA uses field access and
     * {@code @Transient} excludes it, while {@link #isNew()} tells Spring Data to INSERT a
     * freshly constructed head instead of merging it.
     */
    @Transient
    private boolean unsaved = true;

    /**
     * JPA / Holon Datastore no-arg constructor. It must be <em>public</em>: Holon's {@code JpaSave}
     * instantiates entities through {@code Class.newInstance()}, which enforces normal Java access
     * control, so a protected constructor fails with {@code IllegalAccessException} the first time
     * a head is saved — after the row lock was already taken.
     */
    public TenantAuditChainHead() {
    }

    public TenantAuditChainHead(String tenantId, String lastEntryHash, Instant updatedAt) {
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
        this.lastEntryHash = Objects.requireNonNull(lastEntryHash, "lastEntryHash must not be null");
        this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt must not be null");
    }

    @Override
    public String getId() {
        return tenantId;
    }

    @Override
    public boolean isNew() {
        return unsaved;
    }

    @PostLoad
    @PostPersist
    void markPersisted() {
        this.unsaved = false;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getLastEntryHash() {
        return lastEntryHash;
    }

    public void setLastEntryHash(String lastEntryHash) {
        this.lastEntryHash = Objects.requireNonNull(lastEntryHash, "lastEntryHash must not be null");
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt must not be null");
    }
}
