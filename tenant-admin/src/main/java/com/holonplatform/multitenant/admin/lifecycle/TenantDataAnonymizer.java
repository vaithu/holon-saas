package com.holonplatform.multitenant.admin.lifecycle;

/**
 * SPI for participating in tenant data anonymisation.
 *
 * <p>Invoked when a tenant's offboarding disposition is
 * {@link com.holonplatform.multitenant.lifecycle.DataDisposition#ANONYMISE} and the retention
 * window has elapsed. Unlike deletion, the tenant schema is kept, so implementations that
 * operate on tenant-scoped tables can rely on {@link com.holonplatform.multitenant.TenantContext}
 * being bound to the tenant while {@link #anonymise(String)} runs.
 *
 * <p>Implementations must be idempotent: reconciliation retries the step after a crash or
 * failure. Throw to signal failure; the step stays pending and is retried on the next
 * reconciliation run.
 */
@FunctionalInterface
public interface TenantDataAnonymizer {

	/**
	 * Anonymises data belonging to the given tenant.
	 *
	 * @param tenantId the tenant identifier; never null
	 */
	void anonymise(String tenantId);
}
