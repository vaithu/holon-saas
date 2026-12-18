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
 * {@link TenantTableDescriptor}:
 * <ul>
 *   <li><strong>{@link TenantSchemaStrategy#SHARED}</strong> — the connection is the shared
 *       platform connection ({@code registry.getDataSource(null)}, mirroring
 *       {@code TenantAwareDataSource}), so only tenant-discriminated tables can be isolated:
 *       reads and deletes carry a {@code WHERE <tenantColumn> = ?} predicate. A schema-scoped
 *       table cannot be isolated here and is never read or deleted unfiltered; it is reported by
 *       {@link #uncoveredTables(String)} and makes {@link #canErase(String)} false so the caller
 *       sees what is in the way instead of silently erasing every tenant's rows.</li>
 *   <li><strong>{@link TenantSchemaStrategy#SCHEMA_PER_TENANT} /
 *       {@link TenantSchemaStrategy#DATABASE_PER_TENANT}</strong> — the connection returned by
 *       {@code registry.getDataSource(tenantId)} is already scoped to one tenant's schema or
 *       database, so every existing table is covered and is read or deleted with no predicate.</li>
 * </ul>
 *
 * <p>Tables declared by a registry that do not physically exist are skipped silently and are
 * not reported as uncovered: a deployment only creates the tables of the modules it uses, and a
 * missing table holds no rows to erase or export.
 *
 * <p>All tables are inspected on one connection per operation, and {@link #erase(String)} runs
 * every delete inside one transaction so a failure rolls the whole erasure back and propagates —
 * callers treat an exception as a failed disposition step and can safely retry, because erasing
 * an already-erased tenant deletes zero rows and still succeeds.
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
		try (Connection connection = dataSourceFor(tenantId).getConnection()) {
			Inspection inspection = inspect(connection);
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
		try (Connection connection = dataSourceFor(tenantId).getConnection()) {
			return inspect(connection).uncovered();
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
		try (Connection connection = dataSourceFor(tenantId).getConnection()) {
			Inspection inspection = inspect(connection);
			boolean previousAutoCommit = connection.getAutoCommit();
			connection.setAutoCommit(false);
			try {
				int deleted = 0;
				for (TenantTableDescriptor table : inspection.covered()) {
					// Identifiers are interpolated only from validated descriptors (see
					// TenantTableDescriptor's [A-Za-z0-9_]{1,64} pattern); the tenant value is
					// always bound as a parameter, never concatenated.
					String sql = isShared()
							? "DELETE FROM " + table.tableName() + " WHERE " + table.tenantColumn() + " = ?"
							: "DELETE FROM " + table.tableName();
					try (PreparedStatement statement = connection.prepareStatement(sql)) {
						if (isShared()) {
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
					log.debug("Could not restore auto-commit for tenant '{}'", tenantId, restoreFailure);
				}
			}
		}
	}

	@Override
	public Map<String, List<Map<String, Object>>> readDatasets(String tenantId) throws Exception {
		Objects.requireNonNull(tenantId, "tenantId must not be null");
		Map<String, List<Map<String, Object>>> datasets = new LinkedHashMap<>();
		try (Connection connection = dataSourceFor(tenantId).getConnection()) {
			Inspection inspection = inspect(connection);
			for (TenantTableDescriptor table : inspection.covered()) {
				List<Map<String, Object>> rows = new ArrayList<>();
				String sql = isShared()
						? "SELECT * FROM " + table.tableName() + " WHERE " + table.tenantColumn() + " = ?"
						: "SELECT * FROM " + table.tableName();
				try (PreparedStatement statement = connection.prepareStatement(sql)) {
					if (isShared()) {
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
				datasets.put(table.tableName(), rows);
			}
		}
		return datasets;
	}

	// -------------------------------------------------------------------------
	// Internals
	// -------------------------------------------------------------------------

	private boolean isShared() {
		return strategy == TenantSchemaStrategy.SHARED;
	}

	/**
	 * Under {@code SHARED} every tenant shares the platform connection, mirroring
	 * {@code TenantAwareDataSource}; every other strategy asks for the tenant-scoped
	 * connection, which is already pointed at that tenant's schema or database.
	 */
	private DataSource dataSourceFor(String tenantId) {
		return isShared() ? registry.getDataSource(null) : registry.getDataSource(tenantId);
	}

	/**
	 * Determines, on the given connection, which declared tables exist and can be isolated for
	 * the tenant. Returning both lists in one pass keeps existence and coverage consistent
	 * within an operation.
	 */
	private Inspection inspect(Connection connection) throws SQLException {
		Set<String> existing = existingTables(connection);
		List<TenantTableDescriptor> covered = new ArrayList<>();
		List<String> uncovered = new ArrayList<>();
		for (TenantTableDescriptor table : tables) {
			if (!existing.contains(table.tableName().toLowerCase(Locale.ROOT))) {
				// A missing table belongs to a module this deployment does not use; skip it
				// silently instead of reporting it as uncovered.
				continue;
			}
			if (isShared() && !table.tenantDiscriminated()) {
				// Schema-scoped table in a shared schema: no predicate can isolate one tenant,
				// so it is neither read nor erased.
				uncovered.add(table.tableName());
			} else {
				covered.add(table);
			}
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

	private record Inspection(List<TenantTableDescriptor> covered, List<String> uncovered) {
	}
}
