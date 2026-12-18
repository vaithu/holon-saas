package com.holonplatform.multitenant.lifecycle;

/**
 * Narrow SPI used by offboarding to drop a tenant's schema and evict its connection pool
 * without the administration module depending on the optional {@code tenant-data} module.
 *
 * <p>The implementation is supplied by {@code tenant-onboarding} when the data module is present
 * (it delegates to {@code TenantSchemaInitializer#dropSchema} and
 * {@code TenantDataSourceRegistry#evict}). An implementation that reports
 * {@link #canDropSchema()} is also what makes a schema-per-tenant
 * {@link com.holonplatform.multitenant.lifecycle.DataDisposition#DELETE} possible without a
 * {@code TenantDataPurger}: dropping the schema erases the tenant's data. A bean that cannot drop
 * anything does not count — where nothing can erase data at all, deletion and offboarding fail
 * closed unless the operator explicitly sets the relevant unsafe opt-out property.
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

	/**
	 * Whether this implementation can actually drop a tenant schema.
	 *
	 * <p>Deletion and offboarding treat a schema drop as an erasure participant, so they need to
	 * know whether a registered bean can do it. An implementation that is wired without its
	 * delegate (the shared-schema case, where no schema exists to drop) must return
	 * {@code false}: otherwise a tenant would be recorded as purged while nothing was erased.
	 *
	 * <p>Defaults to {@code true} so existing implementations keep their current behaviour.
	 *
	 * @return {@code true} when {@link #dropSchema(String)} can erase a tenant's data
	 */
	default boolean canDropSchema() {
		return true;
	}
}
