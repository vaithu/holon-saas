package com.holonplatform.multitenant.audit.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.audit.AuditAction;
import com.holonplatform.multitenant.audit.AuditEntry;
import com.holonplatform.multitenant.audit.AuditErasureService;
import com.holonplatform.multitenant.audit.AuditSeverity;
import com.holonplatform.multitenant.audit.TenantAuditService;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

/**
 * Default {@link AuditErasureService}.
 *
 * <p>Each erasure is one bulk {@code DELETE} through {@link AuditEntryDatastoreHelper}; the
 * affected-row count is whatever the statement reports, so "erased N entries" in the log and in
 * the marker entry is accurate. The marker entry is written through
 * {@link TenantAuditService#log(AuditEntry)} and joins the same transaction: if the marker
 * cannot be written, the erasure rolls back (fail closed — no unaudited deletion).
 *
 * @since 1.1.0
 */
public class DefaultAuditErasureService implements AuditErasureService {

    private static final Logger log = LoggerFactory.getLogger(DefaultAuditErasureService.class);

    /** Actor recorded on the erasure marker entry — see {@link AuditErasureService}. */
    public static final String ERASURE_MARKER_ACTOR = "system";

    private final AuditEntryDatastoreHelper datastoreHelper;
    private final TenantAuditService auditService;
    /** Optional: clears the chain head on a full erasure so the next entry does not chain to a deleted row. */
    private final AuditChainHeadStore chainHeadStore;

    public DefaultAuditErasureService(AuditEntryDatastoreHelper datastoreHelper,
                                      TenantAuditService auditService) {
        this(datastoreHelper, auditService, null);
    }

    public DefaultAuditErasureService(AuditEntryDatastoreHelper datastoreHelper,
                                      TenantAuditService auditService,
                                      AuditChainHeadStore chainHeadStore) {
        this.datastoreHelper = Objects.requireNonNull(datastoreHelper, "datastoreHelper must not be null");
        this.auditService = Objects.requireNonNull(auditService, "auditService must not be null");
        this.chainHeadStore = chainHeadStore;
    }

    @Override
    @Transactional
    @RequiresPermission("ADMIN")
    public long eraseActor(String tenantId, String actor) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        if (actor == null || actor.isBlank()) {
            throw new IllegalArgumentException("actor must not be blank");
        }
        TenantContext.requireMatchingTenant(tenantId);

        long deleted = datastoreHelper.deleteByTenantIdAndActor(tenantId, actor);
        writeMarker(tenantId, "Erased " + deleted + " audit entries for actor '" + actor + "'");
        log.info("Erased {} audit entries for actor '{}' in tenant '{}'", deleted, actor, tenantId);
        return deleted;
    }

    @Override
    @Transactional
    @RequiresPermission("ADMIN")
    public long eraseResource(String tenantId, String resourceType, String resourceId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        if (resourceType == null || resourceType.isBlank()) {
            throw new IllegalArgumentException("resourceType must not be blank");
        }
        if (resourceId == null || resourceId.isBlank()) {
            throw new IllegalArgumentException("resourceId must not be blank");
        }
        TenantContext.requireMatchingTenant(tenantId);

        long deleted = datastoreHelper.deleteByTenantIdAndResource(tenantId, resourceType, resourceId);
        writeMarker(tenantId, "Erased " + deleted + " audit entries for " + resourceType + " '" + resourceId + "'");
        log.info("Erased {} audit entries for {} '{}' in tenant '{}'",
                deleted, resourceType, resourceId, tenantId);
        return deleted;
    }

    @Override
    @Transactional
    @RequiresPermission("ADMIN")
    public long eraseAll(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        long deleted = datastoreHelper.deleteByTenantId(tenantId);
        if (chainHeadStore != null) {
            // The chain itself is gone; a surviving head would link the next entry to a hash of
            // a row that no longer exists.
            chainHeadStore.resetHead(tenantId);
        }
        // No marker here: eraseAll promises an empty log for the tenant (for example when the
        // tenant itself is being deleted); an entry written afterwards would contradict that.
        log.info("Erased all {} audit entries of tenant '{}'", deleted, tenantId);
        return deleted;
    }

    private void writeMarker(String tenantId, String description) {
        auditService.log(AuditEntry.builder(tenantId, AuditAction.DATA_DELETED)
                .actor(ERASURE_MARKER_ACTOR)
                .severity(AuditSeverity.CRITICAL)
                .description(description)
                .build());
    }
}
