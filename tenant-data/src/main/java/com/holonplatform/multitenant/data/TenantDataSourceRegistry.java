package com.holonplatform.multitenant.data;

import javax.sql.DataSource;
import java.util.Optional;
import java.util.Set;

/**
 * Manages the lifecycle of per-tenant {@link DataSource} instances.
 *
 * <p>Implementations maintain a bounded pool of active DataSources, evicting the
 * least-recently-used entries when capacity is exceeded.
 *
 * <p>The primary implementation is
 * {@link com.holonplatform.multitenant.data.datasource.BoundedTenantDataSourceRegistry}.
 */
public interface TenantDataSourceRegistry extends AutoCloseable {

	/**
	 * Returns the {@link DataSource} for the given tenant, creating it on first access.
	 *
	 * @param tenantId the tenant identifier, or {@code null} for the platform/bootstrap
	 *                 connection (see {@code com.holonplatform.jdbc.TenantDataSourceProvider}'s
	 *                 own {@code null}-means-bootstrap convention)
	 * @return the DataSource for the tenant; never null
	 * @throws TenantDataSourceCreationException if the DataSource cannot be created
	 */
	DataSource getDataSource(String tenantId);

	/**
	 * Explicitly removes and closes the DataSource for the given tenant.
	 * Safe to call even if no DataSource exists for the tenant.
	 *
	 * @param tenantId the tenant identifier; must not be null
	 */
	void evict(String tenantId);

	/**
	 * Returns the set of currently cached tenant IDs.
	 * The returned set is a snapshot; it may change after this call returns.
	 */
	Set<String> activeTenantIds();

	/**
	 * Returns the current number of cached tenant DataSources.
	 */
	int size();

	/**
	 * Returns a snapshot of this registry's state, for health checks, metrics and diagnostics.
	 *
	 * <p>The default implementation reports only what the interface already exposes: the cache
	 * size is used for both pool counts, and the bounds and counters are reported as unknown
	 * ({@code -1} / {@code 0}). Implementations that enforce a bound or a connection budget
	 * override this.
	 *
	 * @return the registry state; never {@code null}
	 */
	default TenantPoolRegistryStatus status() {
		int size = size();
		return new TenantPoolRegistryStatus(size, size, -1, -1, 0L, 0L, 0L);
	}

	/**
	 * Returns the DataSource currently cached for the given tenant <em>without creating one</em>.
	 *
	 * <p>Unlike {@link #getDataSource(String)} this never calls the provider, so it is safe for
	 * health checks and diagnostics: polling it must not open pools as a side effect. The default
	 * implementation always returns empty, because an implementation that cannot answer without
	 * creating a pool must not be asked to.
	 *
	 * @param tenantId the tenant identifier, or {@code null} for the platform/bootstrap connection
	 * @return the cached DataSource, or empty when no pool exists for that tenant
	 */
	default Optional<DataSource> peekDataSource(String tenantId) {
		return Optional.empty();
	}

	/** Closes and disposes all registered DataSources. */
	@Override
	void close();
}

