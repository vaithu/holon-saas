package com.holonplatform.multitenant.billing.schedule;

import com.holonplatform.multitenant.TenantDetails;

import java.util.List;

/**
 * Supplies the tenants a platform-wide billing job must iterate.
 *
 * <p>Billing data lives in each tenant's own schema, so a scheduled job has to enumerate the
 * platform tenant registry and bind each tenant in turn. The default implementation reads the
 * platform {@code tenant} table inside {@link com.holonplatform.multitenant.TenantContext#callInPlatformScope}. Only
 * {@code tenantId} needs to be populated: the id is enough to bind the tenant-aware DataSource.
 *
 * <p>Returning an empty list is a safe no-op; throwing propagates to the job, which records the
 * failure and does not touch any tenant schema.
 */
@FunctionalInterface
public interface BillingTenantDirectory {

    /**
     * @return tenants to process; must not be null
     */
    List<TenantDetails> listTenants();
}
