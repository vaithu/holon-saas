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

    /**
     * Keeps the original single-argument constructor: it is used by existing callers and tests
     * and wires the logging notifier plus no-op metrics, i.e. the same defaults the
     * auto-configuration applies when no custom beans exist.
     */
    public DatabaseTenantAuditService(AuditEntryDatastoreHelper datastoreHelper) {
        this(datastoreHelper, new LoggingCriticalAuditNotifier(), AuditMetricsRecorder.noop());
    }

    @Autowired
    public DatabaseTenantAuditService(AuditEntryDatastoreHelper datastoreHelper,
                                      CriticalAuditNotifier criticalAuditNotifier,
                                      AuditMetricsRecorder metricsRecorder) {
        this.datastoreHelper = Objects.requireNonNull(datastoreHelper, "datastoreHelper must not be null");
        this.criticalAuditNotifier = criticalAuditNotifier != null
                ? criticalAuditNotifier : new LoggingCriticalAuditNotifier();
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : AuditMetricsRecorder.noop();
    }

    // -- Recording ---------------------------------------------------------

    /**
     * Persists an audit entry in the caller's transaction.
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

        // Hash chain: link to the newest hashed entry of this tenant (or GENESIS). The hash is
        // computed before insert because the row is immutable once persisted — an UPDATE is
        // refused by AuditEntry's @PreUpdate guard.
        String previousHash = datastoreHelper.findLatestEntryHash(entry.getTenantId())
                .orElse(AuditHashChain.GENESIS);
        entry.setPreviousHash(previousHash);
        entry.setEntryHash(AuditHashChain.computeHash(entry, previousHash));

        datastoreHelper.save(entry);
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

    private void notifyCritical(AuditEntry entry) {
        try {
            criticalAuditNotifier.onCriticalEntry(entry);
        } catch (RuntimeException e) {
            // The audit row is already persisted (and joins the caller's transaction). An
            // unreachable pager must not roll back the record it was supposed to alert about.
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
     * Erases every audit row of a tenant with one bulk {@code DELETE}.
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
