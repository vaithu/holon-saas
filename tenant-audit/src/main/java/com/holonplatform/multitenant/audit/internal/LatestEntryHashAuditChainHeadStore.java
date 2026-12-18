package com.holonplatform.multitenant.audit.internal;

import com.holonplatform.multitenant.audit.AuditHashChain;

import java.util.Objects;

/**
 * Fallback {@link AuditChainHeadStore} used when no locking JPA infrastructure is available
 * (contexts without an {@code EntityManagerFactory} or transaction manager, unit tests): derives
 * the previous hash from the newest hashed {@code audit_entries} row on every write.
 *
 * <p>This is exactly the behaviour the service had before the chain head existed. It provides no
 * serialisation between concurrent writers; {@code TenantAuditAutoConfiguration} selects
 * {@link JpaAuditChainHeadStore} whenever JPA locking infrastructure is present, which is every
 * JPA-backed deployment.
 *
 * @since 1.2.0
 */
public class LatestEntryHashAuditChainHeadStore implements AuditChainHeadStore {

    private final AuditEntryDatastoreHelper datastoreHelper;

    public LatestEntryHashAuditChainHeadStore(AuditEntryDatastoreHelper datastoreHelper) {
        this.datastoreHelper = Objects.requireNonNull(datastoreHelper, "datastoreHelper must not be null");
    }

    @Override
    public String acquireHead(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return datastoreHelper.findLatestEntryHash(tenantId).orElse(AuditHashChain.GENESIS);
    }

    @Override
    public void advanceHead(String tenantId, String entryHash) {
        // Nothing to advance: the newest persisted entry is the head.
    }
}
