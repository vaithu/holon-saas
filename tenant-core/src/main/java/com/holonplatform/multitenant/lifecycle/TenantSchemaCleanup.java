package com.holonplatform.multitenant.lifecycle;

/**
 * Narrow SPI used by offboarding to drop a tenant's schema and evict its connection pool
 * without the administration module depending on the optional {@code tenant-data} module.
 *
 * <p>The implementation is supplied by {@code tenant-onboarding} when the data module is present
 * (it delegates to {@code TenantSchemaInitializer#dropSchema} and
 * {@code TenantDataSourceRegistry#evict}). When no implementation is registered, offboarding
 * logs a warning: shared-schema deployments have no schema to drop, but a schema-per-tenant
 * deployment missing this bean would leave the terminated tenant's schema behind and must
 * surface that in logs instead of pretending the purge succeeded.
 */
public interface TenantSchemaCleanup {

	/**
	 * Drops the tenant's schema, if one exists. Must be idempotent
	 * ({@code DROP SCHEMA IF EXISTS}).
	 *
	 * @param tenantId the tenant identifier; must not be null
	 */
	void dropSchema(String tenantId);

	/**
	 * Evicts and closes any cached connection pool for the tenant. Safe to call when no pool is
	 * cached and idempotent.
	 */
	default void evictTenantPool(String tenantId) {
	}
}
