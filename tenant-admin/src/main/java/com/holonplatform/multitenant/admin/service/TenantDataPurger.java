package com.holonplatform.multitenant.admin.service;

/**
 * SPI for participating in platform-tenant deletion cleanup.
 *
 * <p>{@link TenantAdminService#delete(String)} removes the control-plane {@code tenant} row.
 * Modules that store data keyed by tenant id in the platform schema — users, billing, audit,
 * settings, invitations, ... — must be purged the same time, otherwise a newly created tenant
 * reusing the same id inherits the old tenant's data. A module can implement this interface and
 * register it as a Spring bean; {@code DatabaseTenantAdminService} invokes every registered
 * purger <strong>before</strong> the tenant row is deleted, inside the same platform-scope
 * transaction.</p>
 *
 * <p>Purgers must be idempotent: a retry after a partial purge must not fail, and a retry of the
 * delete re-invokes every purger (including ones that already succeeded before a later purger
 * failed). A failure is <strong>not</strong> swallowed: it propagates out of the delete, rolls
 * back the transaction so the tenant registry row survives, and lets the operator retry once the
 * cause is fixed. Deleting with no purger and no schema cleanup is refused (fail closed) unless
 * the unsafe opt-out {@code holon.tenant.admin.delete-requires-erasure-participant=false} is
 * set.</p>
 */
@FunctionalInterface
public interface TenantDataPurger {

    /**
     * Purges data belonging to the given tenant.
     *
     * @param tenantId the tenant whose data should be removed; never null
     */
    void purge(String tenantId);
}
