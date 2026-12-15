package com.holonplatform.multitenant.audit.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.audit.AuditRetentionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Objects;

/**
 * Default {@link AuditRetentionService}: one bulk {@code DELETE} per tenant.
 *
 * <p>No {@code @RequiresPermission} gate: this service is only ever invoked by the locked
 * retention scheduler, not by a user-facing API, and a scheduled thread has no principal to
 * check. Erasure (the user-facing equivalent) remains ADMIN-gated in
 * {@link DefaultAuditErasureService}.
 *
 * @since 1.1.0
 */
public class DefaultAuditRetentionService implements AuditRetentionService {

    private static final Logger log = LoggerFactory.getLogger(DefaultAuditRetentionService.class);

    private final AuditEntryDatastoreHelper datastoreHelper;

    public DefaultAuditRetentionService(AuditEntryDatastoreHelper datastoreHelper) {
        this.datastoreHelper = Objects.requireNonNull(datastoreHelper, "datastoreHelper must not be null");
    }

    @Override
    @Transactional
    public long purgeOlderThan(String tenantId, Instant cutoff) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(cutoff, "cutoff must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        long deleted = datastoreHelper.deleteOlderThan(tenantId, cutoff);
        if (deleted > 0) {
            log.info("Retention purged {} audit entries of tenant '{}' created before {}",
                    deleted, tenantId, cutoff);
        }
        return deleted;
    }
}
