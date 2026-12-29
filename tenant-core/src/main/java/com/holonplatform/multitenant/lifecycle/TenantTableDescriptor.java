package com.holonplatform.multitenant.lifecycle;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Declares one table that holds a tenant's data, how that data is scoped, and where the table
 * lives.
 *
 * <p>Two shapes of scoping exist in the framework's own tables:
 * <ul>
 *   <li><strong>tenant-discriminated</strong> — the table has a column (normally
 *       {@code tenant_id}) that identifies the owning tenant. Rows can be isolated with a
 *       predicate, which is what makes row-level erasure and export possible in a shared-schema
 *       deployment.</li>
 *   <li><strong>schema-scoped</strong> — {@link #tenantColumn()} is {@code null}: the table has no
 *       tenant column and its rows belong to whichever schema or database the connection points
 *       at. Such a table can only be read or erased through a connection that is already scoped
 *       to one tenant.</li>
 * </ul>
 *
 * <p>The distinction is the whole reason this descriptor exists: a shared-schema deployment that
 * tries to erase a schema-scoped table would either delete every tenant's rows or silently erase
 * nothing, and both outcomes are worse than refusing.
 *
 * <h2>Where the table lives</h2>
 * <p>{@link #platformScoped()} says the table holds <em>operator</em> data: rows that belong to a
 * tenant but are kept once for all tenants, in the platform schema, instead of once per tenant
 * schema. Dropping a tenant schema therefore does not erase them, so erasure and export must reach
 * them through the platform connection with a tenant predicate. In a deployment with no platform
 * schema of its own the flag has no effect: the operator tables resolve in whatever schema the
 * connection points at.
 *
 * @param tableName      physical table name; must match {@code [A-Za-z0-9_]+}
 * @param tenantColumn   the column identifying the owning tenant, or {@code null} when the table
 *                       has none and is scoped by schema/database only
 * @param module         the framework module that owns the table; used in operator-facing messages
 * @param platformScoped whether the table holds operator data kept in the platform schema
 */
public record TenantTableDescriptor(String tableName, String tenantColumn, String module,
		boolean platformScoped) {

	/** Identifiers are interpolated into SQL, so they are validated, never escaped. */
	private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9_]{1,64}");

	public TenantTableDescriptor {
		Objects.requireNonNull(tableName, "tableName must not be null");
		Objects.requireNonNull(module, "module must not be null");
		if (!IDENTIFIER.matcher(tableName).matches()) {
			throw new IllegalArgumentException("Invalid table name '" + tableName + "'");
		}
		if (tenantColumn != null && !IDENTIFIER.matcher(tenantColumn).matches()) {
			throw new IllegalArgumentException("Invalid tenant column '" + tenantColumn + "'");
		}
		if (module.isBlank()) {
			throw new IllegalArgumentException("module must not be blank");
		}
	}

	/**
	 * Keeps the three-argument shape this descriptor had before operator tables moved to the
	 * platform schema: a table declared this way lives in the tenant schema.
	 *
	 * @param tableName    physical table name
	 * @param tenantColumn the tenant column, or {@code null} for a schema-scoped table
	 * @param module       the owning module
	 */
	public TenantTableDescriptor(String tableName, String tenantColumn, String module) {
		this(tableName, tenantColumn, module, false);
	}

	/** Whether rows of this table can be isolated with a tenant predicate. */
	public boolean tenantDiscriminated() {
		return tenantColumn != null;
	}

	/** A tenant-discriminated descriptor; the column is normally {@code tenant_id}. */
	public static TenantTableDescriptor of(String tableName, String tenantColumn, String module) {
		return new TenantTableDescriptor(tableName, tenantColumn, module, false);
	}

	/** A schema-scoped descriptor for a table with no tenant column. */
	public static TenantTableDescriptor schemaScoped(String tableName, String module) {
		return new TenantTableDescriptor(tableName, null, module, false);
	}

	/**
	 * A tenant-discriminated operator table: the tenant's rows live in the platform schema, shared
	 * with every other tenant, and are isolated with the tenant column.
	 *
	 * @param tableName    physical table name
	 * @param tenantColumn the tenant column; must not be null, since rows of every tenant share
	 *                     this table
	 * @param module       the owning module
	 */
	public static TenantTableDescriptor platform(String tableName, String tenantColumn, String module) {
		Objects.requireNonNull(tenantColumn,
				"an operator table holds every tenant's rows, so it must declare a tenant column");
		return new TenantTableDescriptor(tableName, tenantColumn, module, true);
	}
}