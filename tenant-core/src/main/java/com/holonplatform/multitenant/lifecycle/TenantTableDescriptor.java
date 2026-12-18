package com.holonplatform.multitenant.lifecycle;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Declares one table that holds a tenant's data, and how that data is scoped.
 *
 * <p>Two shapes exist in the framework's own tenant-schema tables:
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
 * @param tableName    physical table name; must match {@code [A-Za-z0-9_]+}
 * @param tenantColumn the column identifying the owning tenant, or {@code null} when the table has
 *                     none and is scoped by schema/database only
 * @param module       the framework module that owns the table; used in operator-facing messages
 */
public record TenantTableDescriptor(String tableName, String tenantColumn, String module) {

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

	/** Whether rows of this table can be isolated with a tenant predicate. */
	public boolean tenantDiscriminated() {
		return tenantColumn != null;
	}

	/** A tenant-discriminated descriptor; the column is normally {@code tenant_id}. */
	public static TenantTableDescriptor of(String tableName, String tenantColumn, String module) {
		return new TenantTableDescriptor(tableName, tenantColumn, module);
	}

	/** A schema-scoped descriptor for a table with no tenant column. */
	public static TenantTableDescriptor schemaScoped(String tableName, String module) {
		return new TenantTableDescriptor(tableName, null, module);
	}
}
