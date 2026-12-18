package com.holonplatform.multitenant.audit.internal;

/**
 * Coordination point for a tenant's audit hash chain head.
 *
 * <p>The audit hash chain is only linear if reading the previous hash, computing the new entry's
 * hash, inserting the entry and advancing the head happen as one serialised step per tenant.
 * {@link DatabaseTenantAuditService#log(com.holonplatform.multitenant.audit.AuditEntry)} drives
 * that sequence through this interface: {@link #acquireHead(String)} before hashing and
 * {@link #advanceHead(String, String)} after the insert, both inside the same transaction.
 *
 * <p>Two implementations ship with the module: {@link JpaAuditChainHeadStore} (locks the
 * {@code tenant_audit_chain_head} row — selected by the auto-configuration whenever JPA locking
 * infrastructure is available) and {@link LatestEntryHashAuditChainHeadStore} (the previous
 * read-newest-hash behaviour, used when it is not).
 *
 * @since 1.2.0
 */
public interface AuditChainHeadStore {

    /**
     * Acquires the tenant's chain head and returns the previous-hash value the new audit entry
     * must chain on ({@code GENESIS} when the tenant has no hashed entry yet).
     *
     * <p>An implementation that supports locking must hold the head lock until the surrounding
     * transaction completes, and must guarantee the head row exists on return.
     *
     * @param tenantId the tenant; must not be null
     * @return the previous hash the new entry links to; never null
     */
    String acquireHead(String tenantId);

    /**
     * Advances the tenant's chain head to {@code entryHash} after the entry was inserted in the
     * same transaction. Must only be called after {@link #acquireHead(String)} in the same
     * transaction.
     *
     * @param tenantId  the tenant; must not be null
     * @param entryHash the newly written entry's hash; must not be null
     */
    void advanceHead(String tenantId, String entryHash);

    /**
     * Removes the tenant's chain head. Used by full erasure, where every audit row is deleted and
     * leaving the head behind would link the next entry to a row that no longer exists. The
     * default implementation is a no-op for stores that derive the head from the entries
     * themselves.
     *
     * @param tenantId the tenant; must not be null
     */
    default void resetHead(String tenantId) {
        // no-op: the newest persisted entry is the head
    }
}
