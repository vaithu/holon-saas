package com.holonplatform.multitenant.audit.internal;

import com.holonplatform.multitenant.audit.AuditHashChain;
import com.holonplatform.multitenant.audit.TenantAuditChainHead;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * JPA-backed {@link AuditChainHeadStore} that serialises audit writes per tenant by locking the
 * {@code tenant_audit_chain_head} row with a pessimistic write lock.
 *
 * <h2>Why pessimistic locking</h2>
 * <p>A pessimistic lock held for the whole insert transaction is the simplest guarantee that the
 * {@code previousHash} read by each writer is the hash of the entry that actually precedes it.
 * An optimistic {@code @Version} with retry would require restarting the caller's transaction —
 * including any business work already done in it — after a collision.
 *
 * <h2>Seeding a head that does not exist yet</h2>
 * <p>The first write for a tenant creates the head row seeded from the newest already-hashed
 * {@code audit_entries} row (or {@link AuditHashChain#GENESIS} when there is none), so a tenant
 * whose entries predate the chain head keeps verifying. The seed is written in its own
 * {@code REQUIRES_NEW} transaction: if a concurrent writer wins the create race, the primary-key
 * violation rolls back only the seed attempt. Letting a joined repository call fail instead would
 * mark the caller's whole transaction rollback-only. After the seed commits, the loop re-reads
 * the row with the lock so this transaction holds the head before handing out its hash — without
 * that re-lock another writer could advance the newly created head in the gap.
 *
 * @since 1.2.0
 */
public class JpaAuditChainHeadStore implements AuditChainHeadStore {

    /** Bounded attempts for the create-if-absent race on the head row. */
    private static final int MAX_HEAD_ATTEMPTS = 5;

    private final TenantAuditChainHeadRepository repository;
    private final AuditEntryDatastoreHelper datastoreHelper;
    private final TransactionTemplate seedTemplate;

    public JpaAuditChainHeadStore(TenantAuditChainHeadRepository repository,
                                  AuditEntryDatastoreHelper datastoreHelper,
                                  PlatformTransactionManager transactionManager) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        this.datastoreHelper = Objects.requireNonNull(datastoreHelper, "datastoreHelper must not be null");
        Objects.requireNonNull(transactionManager, "transactionManager must not be null");
        this.seedTemplate = new TransactionTemplate(transactionManager);
        this.seedTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public String acquireHead(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        for (int attempt = 1; attempt <= MAX_HEAD_ATTEMPTS; attempt++) {
            Optional<TenantAuditChainHead> locked = repository.findByTenantId(tenantId);
            if (locked.isPresent()) {
                return locked.get().getLastEntryHash();
            }
            // First use: seed from the newest hashed entry that already exists, if any.
            String seed = datastoreHelper.findLatestEntryHash(tenantId).orElse(AuditHashChain.GENESIS);
            seedHead(tenantId, seed);
            // Loop in both outcomes: after a successful seed the row must still be locked in
            // *this* transaction before the hash is handed out; after a lost create race the
            // next iteration locks the winner's row.
        }
        throw new IllegalStateException("Could not lock or create the audit chain head for tenant '"
                + tenantId + "' after " + MAX_HEAD_ATTEMPTS + " attempts");
    }

    private void seedHead(String tenantId, String seed) {
        try {
            seedTemplate.executeWithoutResult(status ->
                    repository.saveAndFlush(new TenantAuditChainHead(tenantId, seed, Instant.now())));
        } catch (DataIntegrityViolationException e) {
            // Another writer created the head concurrently; the loop locks that row next.
        }
    }

    @Override
    public void advanceHead(String tenantId, String entryHash) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(entryHash, "entryHash must not be null");
        TenantAuditChainHead head = repository.findByTenantId(tenantId)
                .orElseThrow(() -> new IllegalStateException(
                        "Audit chain head for tenant '" + tenantId + "' disappeared before it could be advanced"));
        head.setLastEntryHash(entryHash);
        head.setUpdatedAt(Instant.now());
        repository.saveAndFlush(head);
    }

    @Override
    public void resetHead(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        repository.findByTenantId(tenantId).ifPresent(repository::delete);
    }
}
