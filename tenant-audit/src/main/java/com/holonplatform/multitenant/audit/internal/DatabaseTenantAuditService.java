package com.holonplatform.multitenant.audit.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.audit.AuditAction;
import com.holonplatform.multitenant.audit.AuditEntry;
import com.holonplatform.multitenant.audit.AuditHashChain;
import com.holonplatform.multitenant.audit.AuditMetricsRecorder;
import com.holonplatform.multitenant.audit.AuditSeverity;
import com.holonplatform.multitenant.audit.CriticalAuditNotifier;
import com.holonplatform.multitenant.audit.TenantAuditService;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Database-backed {@link TenantAuditService} implementation using Holon Datastore.
 *
 * <p>Persists all audit entries to the relational database via Holon's Datastore.
 * Supports tenant isolation, filtering by action/severity, and pagination.
 *
 * <p>This is the sole {@link TenantAuditService} implementation shipped by the framework;
 * a Holon {@code Datastore} bean must be configured (e.g. via {@code holon-datastore-jpa}).
 *
 * <h2>Transactions: success joins, failure starts its own</h2>
 * <p>{@link #log(AuditEntry)} deliberately uses the <em>default</em> {@code REQUIRED}
 * propagation. The audit trail's job is to state what happened; an entry that claims a
 * business operation succeeded while that operation's transaction rolls back is a false
 * record. Joining the caller's transaction makes the audit row commit or roll back atomically
 * with the change it describes. As a consequence a failing audit write marks the business
 * transaction rollback-only and aborts it — that is the intended fail-closed behaviour: no
 * unaudited change is allowed through.
 *
 * <p>{@link #logFailure(AuditEntry)} is the mirror image. It runs in
 * {@link Propagation#REQUIRES_NEW} because at that point the caller's transaction is normally
 * already marked rollback-only, so a joined entry would always be discarded — precisely the
 * entries a security team wants to keep. (This is the argument that used to be applied to
 * {@code log}: it fixed the failure path by breaking the success path.)
 *
 * <h2>Hash chain: serialised per tenant</h2>
 * <p>Each entry's hash links to its predecessor's hash. Reading the head, hashing and inserting
 * without coordination let two concurrent writers read the same predecessor and fork the chain —
 * the integrity verifier then reported the second entry as tampered. {@code log} therefore
 * acquires the tenant's chain head through {@link AuditChainHeadStore} (a pessimistic row lock in
 * {@link JpaAuditChainHeadStore}) before computing the hash and advances it after the insert, all
 * in the same transaction. A rolled-back transaction rolls back the head update together with the
 * entry, so the head never points at a row that was not committed.
 *
 * <h2>CRITICAL alerting fires after commit</h2>
 * <p>The {@link CriticalAuditNotifier} is invoked from an after-commit callback when a
 * transaction is active, and immediately when none is. Alerting from inside the transaction could
 * page about an entry whose transaction subsequently rolls back — a page for a record that never
 * existed; an after-commit callback only fires for entries that were committed.
 *
 * <h2>Why no {@code @RequiresPermission} gate on writes</h2>
 * <p>This is the framework's internal write path, invoked by {@code AuditAspect} on
 * behalf of whichever principal happens to be running the audited business method — not
 * a user-facing admin API. Gating it on {@code AUDIT_WRITE}/{@code ADMIN} meant that any
 * action by a non-admin actor (i.e. most of what is worth auditing) threw
 * {@code PermissionDeniedException} inside the aspect — silently dropping exactly those
 * audit entries. Read operations below remain gated on {@code AUDIT_VIEW}/{@code ADMIN},
 * which is where access control belongs.
 */
@Service
public class DatabaseTenantAuditService implements TenantAuditService {

    private static final Logger log = LoggerFactory.getLogger(DatabaseTenantAuditService.class);

    private final AuditEntryDatastoreHelper datastoreHelper;
    private final CriticalAuditNotifier criticalAuditNotifier;
    private final AuditMetricsRecorder metricsRecorder;
    private final AuditChainHeadStore chainHeadStore;

    /**
     * Keeps the original single-argument constructor: it is used by existing callers and tests
     * and wires the logging notifier plus no-op metrics, i.e. the same defaults the
     * auto-configuration applies when no custom beans exist. Without the extra arguments the head
     * is derived from the newest hashed entry on every write ({@link LatestEntryHashAuditChainHeadStore}),
     * i.e. the previous, unserialised behaviour.
     */
    public DatabaseTenantAuditService(AuditEntryDatastoreHelper datastoreHelper) {
        this(datastoreHelper, new LoggingCriticalAuditNotifier(), AuditMetricsRecorder.noop(),
                new LatestEntryHashAuditChainHeadStore(datastoreHelper));
    }

    public DatabaseTenantAuditService(AuditEntryDatastoreHelper datastoreHelper,
                                      CriticalAuditNotifier criticalAuditNotifier,
                                      AuditMetricsRecorder metricsRecorder) {
        this(datastoreHelper, criticalAuditNotifier, metricsRecorder,
                new LatestEntryHashAuditChainHeadStore(datastoreHelper));
    }

    @Autowired
    public DatabaseTenantAuditService(AuditEntryDatastoreHelper datastoreHelper,
                                      CriticalAuditNotifier criticalAuditNotifier,
                                      AuditMetricsRecorder metricsRecorder,
                                      AuditChainHeadStore chainHeadStore) {
        this.datastoreHelper = Objects.requireNonNull(datastoreHelper, "datastoreHelper must not be null");
        this.criticalAuditNotifier = criticalAuditNotifier != null
                ? criticalAuditNotifier : new LoggingCriticalAuditNotifier();
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : AuditMetricsRecorder.noop();
        this.chainHeadStore = chainHeadStore != null
                ? chainHeadStore : new LatestEntryHashAuditChainHeadStore(this.datastoreHelper);
    }

    // -- Recording ---------------------------------------------------------

    /**
     * Persists an audit entry in the caller's transaction, chained to the tenant's locked chain
     * head.
     *
     * @see TenantAuditService for why this must not be {@code REQUIRES_NEW}
     */
    @Override
    @Transactional
    public void log(AuditEntry entry) {
        Objects.requireNonNull(entry, "entry must not be null");
        // A caller cannot write an audit record into a tenant that is not the bound one.
        TenantContext.requireMatchingTenant(entry.getTenantId());

        // A caller may legitimately pass an entry whose timestamp was not set yet (the
        // builder always sets one, the JPA no-arg constructor does not).
        if (entry.getCreatedAt() == null) {
            entry.setCreatedAt(Instant.now());
        }

        // Hash chain: acquire the tenant's head (locking the head row for this transaction where
        // the store supports it), compute the entry hash from it, insert the entry, then advance
        // the head. The hash is computed before insert because the row is immutable once
        // persisted — an UPDATE is refused by AuditEntry's @PreUpdate guard.
        String previousHash = chainHeadStore.acquireHead(entry.getTenantId());
        entry.setPreviousHash(previousHash);
        entry.setEntryHash(AuditHashChain.computeHash(entry, previousHash));

        datastoreHelper.save(entry);
        chainHeadStore.advanceHead(entry.getTenantId(), entry.getEntryHash());

        recordMetrics(entry);
        if (entry.getSeverity() == AuditSeverity.CRITICAL) {
            notifyCritical(entry);
        }
        log.debug("Audit [{}] {} by '{}': {}",
                entry.getTenantId(), entry.getAction(), entry.getActor(), entry.getDescription());
    }

    private void recordMetrics(AuditEntry entry) {
        try {
            metricsRecorder.recordEntry(entry);
        } catch (RuntimeException e) {
            // Metrics are an observation aid; they must never fail an audit write.
            log.warn("Could not record audit metric for tenant '{}' action '{}': {}",
                    entry.getTenantId(), entry.getAction(), e.getMessage());
        }
    }

    /**
     * Defers the notifier call until the transaction that wrote the entry commits when a
     * transaction is active, and invokes it immediately otherwise. A rollback therefore never
     * pages: a registerSynchronization callback only runs its {@code afterCommit} on commit.
     */
    private void notifyCritical(AuditEntry entry) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    deliverCritical(entry);
                }
            });
        } else {
            deliverCritical(entry);
        }
    }

    private void deliverCritical(AuditEntry entry) {
        try {
            criticalAuditNotifier.onCriticalEntry(entry);
        } catch (RuntimeException e) {
            // The audit row is already committed. An unreachable pager must not surface as a
            // failure of the operation it was supposed to alert about.
            log.error("Critical audit notifier failed for tenant '{}' action '{}' — the audit "
                            + "entry itself was written",
                    entry.getTenantId(), entry.getAction(), e);
        }
    }

    /**
     * Persists an audit entry describing a failed operation, in its own transaction so that it
     * survives the rollback of the caller's transaction.
     */
    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void logFailure(AuditEntry entry) {
        log(entry);
    }

    // -- Query ---------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    @RequiresPermission({"AUDIT_VIEW", "ADMIN"})
    public List<AuditEntry> findByTenant(String tenantId, int offset, int limit) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        validatePagination(offset, limit);
        TenantContext.requireMatchingTenant(tenantId);

        return datastoreHelper.findByTenantIdOrderByCreatedAtDesc(tenantId, offset, limit);
    }

    @Override
    @Transactional(readOnly = true)
    @RequiresPermission({"AUDIT_VIEW", "ADMIN"})
    public List<AuditEntry> findByTenantAndAction(String tenantId, AuditAction action, int offset, int limit) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(action, "action must not be null");
        validatePagination(offset, limit);
        TenantContext.requireMatchingTenant(tenantId);

        return datastoreHelper.findByTenantIdAndAction(tenantId, action, offset, limit);
    }

    @Override
    @Transactional(readOnly = true)
    @RequiresPermission({"AUDIT_VIEW", "ADMIN"})
    public List<AuditEntry> findByTenantAndSeverity(String tenantId, AuditSeverity severity, int offset, int limit) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(severity, "severity must not be null");
        validatePagination(offset, limit);
        TenantContext.requireMatchingTenant(tenantId);

        return datastoreHelper.findByTenantIdAndSeverity(tenantId, severity, offset, limit);
    }

    @Override
    @Transactional(readOnly = true)
    @RequiresPermission({"AUDIT_VIEW", "ADMIN"})
    public Optional<AuditEntry> findLatest(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        return datastoreHelper.findFirstByTenantIdOrderByCreatedAtDesc(tenantId);
    }

    // -- Count ----------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    @RequiresPermission({"AUDIT_VIEW", "ADMIN"})
    public long count(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        return datastoreHelper.countByTenantId(tenantId);
    }

    @Override
    @Transactional(readOnly = true)
    @RequiresPermission({"AUDIT_VIEW", "ADMIN"})
    public long countBySeverity(String tenantId, AuditSeverity severity) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(severity, "severity must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        return datastoreHelper.countByTenantIdAndSeverity(tenantId, severity);
    }

    // -- Lifecycle ---------------------------------------------------------------

    /**
     * Erases every audit row of a tenant with one bulk {@code DELETE}, together with the tenant's
     * chain head: with no rows left, a surviving head would link the next entry to a hash whose
     * row no longer exists.
     *
     * <p>The reported count is the number of rows the statement actually removed — it used to
     * be a separate {@code COUNT} followed by a single-row delete, which logged the full count
     * while erasing one row.
     */
    @Override
    @Transactional
    @RequiresPermission("ADMIN")
    public void deleteAll(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        long deleted = datastoreHelper.deleteByTenantId(tenantId);
        chainHeadStore.resetHead(tenantId);
        log.info("Deleted {} audit entries for tenant '{}'", deleted, tenantId);
    }

    // -- Helpers ---------------------------------------------------------------

    private void validatePagination(int offset, int limit) {
        if (offset < 0) {
            throw new IllegalArgumentException("offset must not be negative");
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be greater than zero");
        }
    }
}
