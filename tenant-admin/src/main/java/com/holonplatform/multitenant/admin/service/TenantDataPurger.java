package com.holonplatform.multitenant.admin.service;

/**
 * SPI for participating in platform-tenant deletion cleanup.
 *
 * <p>{@link TenantAdminService#delete(String)} removes the control-plane {@code tenant} row.
 * Modules that store data keyed by tenant id in the platform schema — users, billing, audit,
 * settings, invitations, ... — must be purged the same time, otherwise a newly created tenant
 * reusing the same id inherits the old tenant's data. A module can implement this interface and
 * register it as a Spring bean; {@code DatabaseTenantAdminService} invokes every participant
 * that reports {@link #canPurge(String) canPurge} for that tenant <strong>before</strong> the
 * tenant row is deleted, inside the same platform-scope transaction. A bean that reports
 * {@code canPurge == false} is skipped: registering a bean is not the same as being able to
 * erase this tenant's data.</p>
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
     * Whether this purger can actually erase the given tenant's data.
     *
     * <p>A registered bean is not the same as a participant that can erase this tenant's data:
     * a purger that depends on an optional backend, on tables that do not exist in this
     * deployment, or on a capability that is unavailable for one tenant must say so here rather
     * than being counted as a participant that silently erases nothing. Participants that report
     * {@code false} are skipped (with a warning naming the class) and do not satisfy the
     * fail-closed "purge participant required" check.
     *
     * <p>Defaults to {@code true} so existing purgers keep participating; an implementation that
     * can fail to erase must override this and check the same condition it needs in
     * {@link #purge(String)}. A throwing capability check is treated as a failure of the step,
     * not as "capable".
     *
     * @param tenantId the tenant whose data would be erased; never null
     * @return {@code true} when {@link #purge(String)} can erase this tenant's data
     */
    default boolean canPurge(String tenantId) {
        return true;
    }

    /**
     * Purges data belonging to the given tenant.
     *
     * @param tenantId the tenant whose data should be removed; never null
     */
    void purge(String tenantId);
}
