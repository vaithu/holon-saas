package com.holonplatform.multitenant.audit;

import java.time.Instant;

/**
 * Bulk deletion of audit entries older than a cutoff, used by the retention job.
 *
 * <p>Separated from {@link AuditErasureService} because retention is a housekeeping policy
 * (driven by the locked scheduler, no user principal) whereas erasure is an authorised,
 * permission-gated destructive request. Neither path counts rows before deleting: the bulk
 * {@code DELETE}'s affected count is the number of rows removed.
 *
 * @since 1.1.0
 */
public interface AuditRetentionService {

    /**
     * Deletes every audit entry of {@code tenantId} created strictly before {@code cutoff}.
     *
     * @param tenantId the tenant; must not be null
     * @param cutoff   exclusive upper bound on {@code createdAt}; must not be null
     * @return the number of rows actually deleted
     */
    long purgeOlderThan(String tenantId, Instant cutoff);
}
