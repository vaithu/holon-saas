package com.holonplatform.multitenant.data.lifecycle;

import com.holonplatform.multitenant.data.TenantDataSourceRegistry;
import com.holonplatform.multitenant.data.TenantSchemaStrategy;
import com.holonplatform.multitenant.lifecycle.TenantTableDataAccess;
import com.holonplatform.multitenant.lifecycle.TenantTableDescriptor;
import com.holonplatform.multitenant.lifecycle.TenantTableRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * JDBC implementation of {@link TenantTableDataAccess} over the tables contributed by
 * {@link TenantTableRegistry} beans.
 *
 * <p>Row-level erasure and export, complementary to schema dropping: in a
 * {@link TenantSchemaStrategy#SHARED} deployment there is no schema to drop, and in a
 * {@link TenantSchemaStrategy#DATABASE_PER_TENANT} deployment the database belongs to the
 * application. This implementation isolates rows per table according to its
 * {@link TenantTableDescriptor} and according to where the table lives:
 * <ul>
 *   <li><strong>operator tables</strong> ({@link TenantTableDescriptor#platformScoped()}) hold
 *       every tenant's rows in the platform schema, so they are read and deleted through the
 *       platform connection ({@code registry.getDataSource(null)}) with a
 *       {@code WHERE <tenantColumn> = ?} predicate — dropping the tenant schema does not touch
 *       them, which is exactly why they need an erasure path of their own;</li>
 *   <li><strong>{@link TenantSchemaStrategy#SHARED}</strong> — the connection is the shared
 *       platform connection ({@code registry.getDataSource(null)}, mirroring
 *       {@code TenantAwareDataSource}), so only tenant-discriminated tables can be isolated:
 *       reads and deletes carry the same predicate. A schema-scoped table cannot be isolated here
 *       and is never read or deleted unfiltered; it is reported by {@link #uncoveredTables(String)}
 *       and makes {@link #canErase(String)} false so the caller sees what is in the way instead of
 *       silently erasing every tenant's rows;</li>
 *   <li><strong>{@link TenantSchemaStrategy#SCHEMA_PER_TENANT} /
 *       {@link TenantSchemaStrategy#DATABASE_PER_TENANT}</strong> — the connection returned by
 *       {@code registry.getDataSource(tenantId)} is already scoped to one tenant's schema or
 *       database, so every existing tenant-schema table is covered and is read or deleted with no
 *       predicate. Under {@code DATABASE_PER_TENANT} the operator tables live in the tenant's own
 *       database, so they are treated exactly like any other table there.</li>
 * </ul>
 *
 * <p>Tables declared by a registry that do not physically exist are skipped silently and are
 * not reported as uncovered: a deployment only creates the tables of the modules it uses, and a
 * missing table holds no rows to erase or export.
 *
 * <h2>Two connections, two transactions</h2>
 * <p>When a deployment has both tenant-schema and platform tables, erasure and export run over
 * two connections — the tenant's and the platform's — and there is no distributed transaction
 * between them. Each connection's statements therefore commit on their own, tenant schema first.
 * A failure after the first commit leaves the second location untouched; erasing is idempotent
 * (erasing an already-erased tenant deletes zero rows and still succeeds), so a retry finishes the
 * job. Callers treat an exception as a failed disposition step and must be prepared to retry.
 */
public class SqlTenantTableDataAccess implements TenantTableDataAccess {

	private static final Logger log = LoggerFactory.getLogger(SqlTenantTableDataAccess.class);

	private final TenantDataSourceRegistry registry;
	private final TenantSchemaStrategy strategy;
	private final List<TenantTableDescriptor> tables;

	/**
	 * Builds the data access from the registry beans' descriptors.
	 *
	 * <p>Descriptors are merged in declaration order. Two registries declaring the same table
	 * with the same tenant column are collapsed (the first declaration wins, so a table declared
	 * by two module registries is still handled once); two declarations for the same table with
	 * different tenant columns throw, because erasing with the wrong predicate would silently
	 * leave rows behind or hit another tenant's rows.
	 *
	 * @param registry   per-tenant DataSource registry; must not be null
	 * @param strategy   deployment schema strategy; must not be null
	 * @param registries the registry beans to merge; must not be null
	 */
	public SqlTenantTableDataAccess(TenantDataSourceRegistry registry, TenantSchemaStrategy strategy,
			List<TenantTableRegistry> registries) {
		this.registry = Objects.requireNonNull(registry, "registry must not be null");
		this.strategy = Objects.requireNonNull(strategy, "strategy must not be null");
		Objects.requireNonNull(registries, "registries must not be null");

		Map<String, TenantTableDescriptor> merged = new LinkedHashMap<>();
		for (TenantTableRegistry tableRegistry : registries) {
			Objects.requireNonNull(tableRegistry, "registry entry must not be null");
			List<TenantTableDescriptor> declared = tableRegistry.tables();
			if (declared == null) {
				throw new IllegalStateException("TenantTableRegistry returned a null table list");
			}
			for (TenantTableDescriptor descriptor : declared) {
				if (descriptor == null) {
					throw new IllegalStateException("TenantTableRegistry declared a null descriptor");
				}
				// Case-fold the merge key: unquoted identifiers fold case in the database, so
				// two descriptors differing only in case address the same physical table.
				String key = descriptor.tableName().toLowerCase(Locale.ROOT);
				TenantTableDescriptor existing = merged.get(key);
				if (existing == null) {
					merged.put(key, descriptor);
				} else if (!Objects.equals(existing.tenantColumn(), descriptor.tenantColumn())) {
					throw new IllegalStateException("Conflicting tenant table declarations for '"
							+ descriptor.tableName() + "': " + existing.module() + " declares tenant column '"
							+ existing.tenantColumn() + "', " + descriptor.module() + " declares '"
							+ descriptor.tenantColumn() + "'");
				}
			}
		}
		this.tables = List.copyOf(merged.values());
	}

	@Override
	public List<TenantTableDescriptor> tables() {
		return tables;
	}

	@Override
	public boolean canErase(String tenantId) {
		Objects.requireNonNull(tenantId, "tenantId must not be null");
		try (Locations locations = openLocations(tenantId)) {
			Inspection inspection = inspect(locations);
			// Fail closed on both counts. An existing table that cannot be isolated must not be
			// ignored, and an implementation that found no table at all must not claim it can
			// erase this tenant's data: a participant that would erase nothing is not an erasure
			// participant, and counting it would let offboarding record a purge that never ran.
			return inspection.uncovered().isEmpty() && !inspection.covered().isEmpty();
		} catch (SQLException e) {
			log.warn("Could not inspect tenant tables for tenant '{}' — reporting that nothing can be "
					+ "erased", tenantId, e);
			return false;
		}
	}

	@Override
	public List<String> uncoveredTables(String tenantId) {
		Objects.requireNonNull(tenantId, "tenantId must not be null");
		try (Locations locations = openLocations(tenantId)) {
			return inspect(locations).uncovered();
		} catch (SQLException e) {
			// Fail closed: without a successful inspection we cannot claim any table is
			// covered, so report every declared table as uncovered rather than claiming the
			// erasure is safe.
			log.warn("Could not inspect tenant tables for tenant '{}' — reporting every declared table "
					+ "as uncovered", tenantId, e);
			return tables.stream().map(TenantTableDescriptor::tableName).toList();
		}
	}

	@Override
	public int erase(String tenantId) throws Exception {
		Objects.requireNonNull(tenantId, "tenantId must not be null");
		try (Locations locations = openLocations(tenantId)) {
			int deleted = 0;
			for (Covered group : inspect(locations).covered()) {
				deleted += deleteAll(group, tenantId);
			}
			return deleted;
		}
	}

	@Override
	public Map<String, List<Map<String, Object>>> readDatasets(String tenantId) throws Exception {
		Objects.requireNonNull(tenantId, "tenantId must not be null");
		Map<String, List<Map<String, Object>>> datasets = new LinkedHashMap<>();
		try (Locations locations = openLocations(tenantId)) {
			for (Covered group : inspect(locations).covered()) {
				for (TenantTableDescriptor table : group.tables()) {
					datasets.put(table.tableName(), read(group, table, tenantId));
				}
			}
		}
		return datasets;
	}

	// -------------------------------------------------------------------------
	// Statements
	// -------------------------------------------------------------------------

	private int deleteAll(Covered group, String tenantId) throws Exception {
		Connection connection = group.connection();
		boolean previousAutoCommit = connection.getAutoCommit();
		connection.setAutoCommit(false);
		try {
			int deleted = 0;
			for (TenantTableDescriptor table : group.tables()) {
				// Identifiers are interpolated only from validated descriptors (see
				// TenantTableDescriptor's [A-Za-z0-9_]{1,64} pattern); the tenant value is
				// always bound as a parameter, never concatenated.
				String sql = group.predicate()
						? "DELETE FROM " + table.tableName() + " WHERE " + table.tenantColumn() + " = ?"
						: "DELETE FROM " + table.tableName();
				try (PreparedStatement statement = connection.prepareStatement(sql)) {
					if (group.predicate()) {
						statement.setString(1, tenantId);
					}
					deleted += statement.executeUpdate();
				}
			}
			connection.commit();
			return deleted;
		} catch (Exception e) {
			try {
				connection.rollback();
			} catch (SQLException rollbackFailure) {
				e.addSuppressed(rollbackFailure);
			}
			throw e;
		} finally {
			try {
				connection.setAutoCommit(previousAutoCommit);
			} catch (SQLException restoreFailure) {
				log.debug("Could not restore auto-commit while erasing tenant '{}'", tenantId, restoreFailure);
			}
		}
	}

	private List<Map<String, Object>> read(Covered group, TenantTableDescriptor table, String tenantId)
			throws SQLException {
		List<Map<String, Object>> rows = new ArrayList<>();
		String sql = group.predicate()
				? "SELECT * FROM " + table.tableName() + " WHERE " + table.tenantColumn() + " = ?"
				: "SELECT * FROM " + table.tableName();
		try (PreparedStatement statement = group.connection().prepareStatement(sql)) {
			if (group.predicate()) {
				statement.setString(1, tenantId);
			}
			try (ResultSet resultSet = statement.executeQuery()) {
				ResultSetMetaData meta = resultSet.getMetaData();
				int columnCount = meta.getColumnCount();
				while (resultSet.next()) {
					Map<String, Object> row = new LinkedHashMap<>();
					for (int i = 1; i <= columnCount; i++) {
						String name = meta.getColumnLabel(i);
						if (name == null || name.isBlank()) {
							name = meta.getColumnName(i);
						}
						row.put(name, resultSet.getObject(i));
					}
					rows.add(row);
				}
			}
		}
		return rows;
	}

	// -------------------------------------------------------------------------
	// Locations
	// -------------------------------------------------------------------------

	/** Whether the operator tables live in the platform schema in this deployment. */
	private boolean platformLocation() {
		return strategy == TenantSchemaStrategy.SCHEMA_PER_TENANT;
	}

	private boolean isShared() {
		return strategy == TenantSchemaStrategy.SHARED;
	}

	/**
	 * The connections an operation runs over. {@code tenant} is null under {@code SHARED}, where
	 * the shared connection is the only one; {@code platform} is null when this deployment has no
	 * operator tables in the platform schema.
	 */
	private static final class Locations implements AutoCloseable {

		private final Connection tenant;
		private final Connection platform;

		Locations(Connection tenant, Connection platform) {
			this.tenant = tenant;
			this.platform = platform;
		}

		Connection tenant() {
			return tenant;
		}

		Connection platform() {
			return platform;
		}

		@Override
		public void close() {
			closeQuietly(tenant);
			if (platform != tenant) {
				closeQuietly(platform);
			}
		}

		private void closeQuietly(Connection connection) {
			if (connection == null) {
				return;
			}
			try {
				connection.close();
			} catch (SQLException e) {
				log.debug("Could not close a connection used for tenant data access", e);
			}
		}
	}

	private Locations openLocations(String tenantId) throws SQLException {
		if (isShared()) {
			return new Locations(null, registry.getDataSource(null).getConnection());
		}
		Connection tenant = registry.getDataSource(tenantId).getConnection();
		Connection platform = null;
		if (platformLocation() && tables.stream().anyMatch(TenantTableDescriptor::platformScoped)) {
			platform = registry.getDataSource(null).getConnection();
		}
		return new Locations(tenant, platform);
	}

	/**
	 * Determines which declared tables exist and can be isolated for the tenant, on the connection
	 * each one lives on. Returning both lists in one pass keeps existence and coverage consistent
	 * within an operation.
	 */
	private Inspection inspect(Locations locations) throws SQLException {
		// At most two connections exist, so both are scanned up front rather than lazily: a
		// checked SQLException from the metadata scan then propagates as itself.
		Set<String> existingTenant = locations.tenant() != null
				? existingTables(locations.tenant())
				: Set.of();
		Set<String> existingPlatform = locations.platform() != null
				? existingTables(locations.platform())
				: Set.of();
		List<TenantTableDescriptor> tenantTables = new ArrayList<>();
		List<TenantTableDescriptor> platformTables = new ArrayList<>();
		List<String> uncovered = new ArrayList<>();

		for (TenantTableDescriptor table : tables) {
			boolean platform = locations.platform() != null
					&& (isShared() || (platformLocation() && table.platformScoped()));
			Connection connection = platform ? locations.platform() : locations.tenant();
			if (connection == null) {
				// No connection for this location in this deployment; nothing to inspect.
				continue;
			}
			Set<String> existing = platform ? existingPlatform : existingTenant;
			if (!existing.contains(table.tableName().toLowerCase(Locale.ROOT))) {
				// A missing table belongs to a module this deployment does not use; skip it
				// silently instead of reporting it as uncovered.
				continue;
			}
			if (platform && !table.tenantDiscriminated()) {
				// Schema-scoped table on a connection that sees every tenant: no predicate can
				// isolate one tenant, so it is neither read nor erased.
				uncovered.add(table.tableName());
				continue;
			}
			(platform ? platformTables : tenantTables).add(table);
		}

		List<Covered> covered = new ArrayList<>();
		if (!tenantTables.isEmpty()) {
			covered.add(new Covered(locations.tenant(), false, List.copyOf(tenantTables)));
		}
		if (!platformTables.isEmpty()) {
			covered.add(new Covered(locations.platform(), true, List.copyOf(platformTables)));
		}
		return new Inspection(List.copyOf(covered), List.copyOf(uncovered));
	}

	/**
	 * Lists the tables visible in the connection's current schema, lowercased so lookup is
	 * independent of how the driver folds unquoted identifiers (H2 uppercases, PostgreSQL
	 * lowercases). Scanning schema-scoped metadata rather than matching a name pattern avoids
	 * {@code _} being interpreted as a JDBC wildcard and avoids matching a table in another
	 * tenant's schema.
	 */
	private Set<String> existingTables(Connection connection) throws SQLException {
		DatabaseMetaData meta = connection.getMetaData();
		String schema;
		try {
			schema = connection.getSchema();
		} catch (SQLException e) {
			// Driver does not expose the current schema; fall back to scanning all schemas the
			// connection can see.
			schema = null;
		}
		if (schema != null && schema.isEmpty()) {
			schema = null;
		}
		Set<String> existing = new HashSet<>();
		try (ResultSet tablesRs = meta.getTables(connection.getCatalog(), schema, null, null)) {
			while (tablesRs.next()) {
				String type = tablesRs.getString("TABLE_TYPE");
				if (type != null && !"TABLE".equalsIgnoreCase(type) && !"BASE TABLE".equalsIgnoreCase(type)) {
					continue;
				}
				String name = tablesRs.getString("TABLE_NAME");
				if (name != null) {
					existing.add(name.toLowerCase(Locale.ROOT));
				}
			}
		}
		return existing;
	}

	/** One connection's share of the work: its tables, and whether they need a tenant predicate. */
	private record Covered(Connection connection, boolean predicate, List<TenantTableDescriptor> tables) {
	}

	private record Inspection(List<Covered> covered, List<String> uncovered) {
	}
}