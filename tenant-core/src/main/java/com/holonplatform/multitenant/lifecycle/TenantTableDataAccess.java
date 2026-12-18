package com.holonplatform.multitenant.lifecycle;

import java.util.List;
import java.util.Map;

/**
 * Reads and erases the rows of the tenant tables declared by {@link TenantTableRegistry} beans.
 *
 * <p>This is the row-level counterpart of {@link TenantSchemaCleanup}: dropping a schema erases a
 * schema-per-tenant deployment, but a shared-schema deployment has no schema to drop, and a
 * database-per-tenant deployment's database belongs to the application. Without a row-level
 * participant those deployments have no erasure path at all, and an export would contain nothing
 * but the platform tenant registry row.
 *
 * <h2>Capability, not presence</h2>
 * <p>Whether rows can be isolated depends on the deployment and on the tables that actually
 * exist: a schema-scoped table (no tenant column) cannot be isolated in a shared schema, and a
 * table belonging to a module the application does not use does not exist at all. Callers must
 * therefore ask {@link #canErase(String)} — a registered implementation says nothing about
 * whether it can erase this tenant's data — and may inspect {@link #uncoveredTables(String)} to
 * tell an operator exactly what is in the way.
 *
 * <p>Implementations must be idempotent: erasing a tenant twice must succeed the second time, and
 * a partially applied erasure must be safe to repeat.
 */
public interface TenantTableDataAccess {

	/**
	 * The tables this implementation covers, in a stable order.
	 *
	 * @return the descriptors; never null
	 */
	List<TenantTableDescriptor> tables();

	/**
	 * Whether {@link #erase(String)} can erase every existing tenant table for the given tenant.
	 *
	 * <p>Must be {@code false} when no declared table exists at all: an implementation that would
	 * erase nothing is not an erasure participant, and counting it would let a caller record a
	 * purge that never ran.
	 *
	 * @param tenantId the tenant; never null
	 * @return {@code true} when at least one table exists and none is left unerased
	 */
	boolean canErase(String tenantId);

	/**
	 * The existing tables that cannot be isolated for the given tenant, and are therefore left
	 * untouched by {@link #erase(String)}.
	 *
	 * @param tenantId the tenant; never null
	 * @return the table names; empty when everything is covered
	 */
	List<String> uncoveredTables(String tenantId);

	/**
	 * Erases the tenant's rows from every table this implementation can isolate.
	 *
	 * @param tenantId the tenant; never null
	 * @return the number of rows deleted across all tables
	 * @throws Exception when the erasure fails; callers treat that as a failed disposition step
	 */
	int erase(String tenantId) throws Exception;

	/**
	 * Reads the tenant's rows, grouped by table name.
	 *
	 * <p>Tables that do not exist, or that cannot be isolated for this tenant, are omitted rather
	 * than read unfiltered: exporting another tenant's rows would be a data leak, not a partial
	 * export.
	 *
	 * @param tenantId the tenant; never null
	 * @return table name to rows (column name to value, in column order); never null
	 * @throws Exception when a table cannot be read
	 */
	Map<String, List<Map<String, Object>>> readDatasets(String tenantId) throws Exception;
}
