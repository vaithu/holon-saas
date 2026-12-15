package com.holonplatform.multitenant.admin.service;

/**
 * SPI for participating in platform-tenant deletion cleanup.
 *
 * <p>{@link TenantAdminService#delete(String)} removes only the control-plane {@code tenant} row.
 * Modules that store data keyed by tenant id in the platform schema — users, billing, audit,
 * settings, invitations, ... — must be purged the same time, otherwise a newly created tenant
 * reusing the same id inherits the old tenant's data. A module can implement this interface and
 * register it as a Spring bean; {@code DatabaseTenantAdminService} invokes every registered
 * purger after the tenant row deletion has committed.</p>
 *
 * <p>Purgers must be idempotent: a retry after a partial purge must not fail. Failures are logged
 * at ERROR and do not prevent the remaining purgers or the event publication from running.</p>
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
