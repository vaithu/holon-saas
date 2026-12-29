package com.holonplatform.multitenant.data.lifecycle;

import com.holonplatform.multitenant.data.TenantDataSourceRegistry;
import com.holonplatform.multitenant.data.TenantSchemaStrategy;
import com.holonplatform.multitenant.lifecycle.FrameworkTenantTables;
import com.holonplatform.multitenant.lifecycle.TenantTableDescriptor;
import com.holonplatform.multitenant.lifecycle.TenantTableRegistry;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * H2-backed tests for {@link SqlTenantTableDataAccess}: tenant isolation in a shared schema,
 * schema-scoped erasure for schema-per-tenant, missing-table handling, idempotency and the
 * descriptor merge rules.
 */
class SqlTenantTableDataAccessTest {

	private DataSource dataSource;

	@BeforeEach
	void createDatabase() {
		JdbcDataSource h2 = new JdbcDataSource();
		h2.setURL("jdbc:h2:mem:tenantdata_" + UUID.randomUUID().toString().replace("-", "")
				+ ";DB_CLOSE_DELAY=-1");
		h2.setUser("sa");
		h2.setPassword("");
		dataSource = h2;
	}

	// -------------------------------------------------------------------------
	// SHARED
	// -------------------------------------------------------------------------

	@Test
	void shared_readDatasets_returnsOnlyTheTenantsRows_andOmitsSchemaScopedAndMissingTables() throws Exception {
		createSharedTables();
		TenantDataSourceRegistry registry = sharedRegistry(dataSource);
		SqlTenantTableDataAccess access = new SqlTenantTableDataAccess(
				registry, TenantSchemaStrategy.SHARED, List.of(testRegistry()));

		Map<String, List<Map<String, Object>>> datasets = access.readDatasets("acme");

		// tenant_billing_invoice_sequence exists but has no tenant column -> cannot be isolated;
		// whatsapp_message does not exist -> skipped.
		assertThat(datasets).containsOnlyKeys("tenant_users");
		assertThat(datasets.get("tenant_users")).hasSize(1);
		assertThat(datasets.get("tenant_users").get(0))
				.containsEntry("USER_ID", "u1")
				.containsEntry("TENANT_ID", "acme");
		verify(registry, never()).getDataSource("acme");
	}

	@Test
	void shared_reportsExistingSchemaScopedTableAsUncovered_andCannotErase() throws Exception {
		createSharedTables();
		SqlTenantTableDataAccess access = new SqlTenantTableDataAccess(
				sharedRegistry(dataSource), TenantSchemaStrategy.SHARED, List.of(testRegistry()));

		assertThat(access.uncoveredTables("acme")).containsExactly("tenant_billing_invoice_sequence");
		assertThat(access.canErase("acme")).isFalse();
	}

	@Test
	void shared_erase_deletesOnlyTheRequestedTenantsRows_andLeavesSchemaScopedTableUntouched() throws Exception {
		createSharedTables();
		SqlTenantTableDataAccess access = new SqlTenantTableDataAccess(
				sharedRegistry(dataSource), TenantSchemaStrategy.SHARED, List.of(testRegistry()));

		int deleted = access.erase("acme");

		assertThat(deleted).isEqualTo(1);
		assertThat(count("tenant_users WHERE tenant_id = 'acme'")).isZero();
		assertThat(count("tenant_users WHERE tenant_id = 'globex'")).isEqualTo(1);
		// The schema-scoped table is never deleted unfiltered in a shared schema.
		assertThat(count("tenant_billing_invoice_sequence")).isEqualTo(1);
	}

	@Test
	void shared_missingTablesAreSkippedAndNotReportedUncovered() throws Exception {
		// Only tenant_users exists; every other framework table is missing in this deployment.
		execute(
				"CREATE TABLE tenant_users (id BIGINT PRIMARY KEY, user_id VARCHAR(64) NOT NULL, "
						+ "tenant_id VARCHAR(64) NOT NULL, email VARCHAR(128) NOT NULL)",
				"INSERT INTO tenant_users (id, user_id, tenant_id, email) "
						+ "VALUES (1, 'u1', 'acme', 'u1@acme.test')",
				"INSERT INTO tenant_users (id, user_id, tenant_id, email) "
						+ "VALUES (2, 'u2', 'globex', 'u2@globex.test')");
		SqlTenantTableDataAccess access = new SqlTenantTableDataAccess(
				sharedRegistry(dataSource), TenantSchemaStrategy.SHARED,
				List.of(FrameworkTenantTables.registry()));

		// The framework registry declares both locations: the tenant-schema tables and the
		// operator tables, which under SHARED resolve in this same shared schema.
		assertThat(access.tables()).containsExactlyElementsOf(frameworkTables());
		// tenant_billing_invoice_sequence is schema-scoped but absent -> not uncovered.
		assertThat(access.uncoveredTables("acme")).isEmpty();
		assertThat(access.canErase("acme")).isTrue();
		assertThat(access.readDatasets("acme")).containsOnlyKeys("tenant_users");

		assertThat(access.erase("acme")).isEqualTo(1);
		assertThat(access.erase("acme")).isZero();
		assertThat(count("tenant_users WHERE tenant_id = 'globex'")).isEqualTo(1);
	}

	@Test
	void shared_noExistingTable_cannotClaimToEraseAnything() throws Exception {
		// An empty database: every declared framework table is missing, so this implementation
		// would erase nothing and must not count as an erasure participant.
		SqlTenantTableDataAccess access = new SqlTenantTableDataAccess(
				sharedRegistry(dataSource), TenantSchemaStrategy.SHARED,
				List.of(FrameworkTenantTables.registry()));

		assertThat(access.uncoveredTables("acme")).isEmpty();
		assertThat(access.canErase("acme")).isFalse();
		assertThat(access.readDatasets("acme")).isEmpty();
		assertThat(access.erase("acme")).isZero();
	}

	@Test
	void shared_readDatasets_preservesColumnOrderAndValues() throws Exception {
		execute(
				"CREATE TABLE probe_table (id BIGINT PRIMARY KEY, tenant_id VARCHAR(64) NOT NULL, "
						+ "amount DECIMAL(10,2), note VARCHAR(64))",
				"INSERT INTO probe_table (id, tenant_id, amount, note) "
						+ "VALUES (7, 'acme', 12.50, 'hello')");
		TenantTableRegistry registry = () -> List.of(
				TenantTableDescriptor.of("probe_table", "tenant_id", "test"));
		SqlTenantTableDataAccess access = new SqlTenantTableDataAccess(
				sharedRegistry(dataSource), TenantSchemaStrategy.SHARED, List.of(registry));

		Map<String, List<Map<String, Object>>> datasets = access.readDatasets("acme");

		Map<String, Object> row = datasets.get("probe_table").get(0);
		assertThat(row).isInstanceOf(LinkedHashMap.class);
		assertThat(row.keySet()).containsExactly("ID", "TENANT_ID", "AMOUNT", "NOTE");
		assertThat(((Number) row.get("ID")).longValue()).isEqualTo(7L);
		assertThat(row.get("TENANT_ID")).isEqualTo("acme");
		assertThat((BigDecimal) row.get("AMOUNT")).isEqualByComparingTo("12.50");
		assertThat(row.get("NOTE")).isEqualTo("hello");
	}

	@Test
	void shared_cannotInspectDatabase_failsClosed() throws Exception {
		DataSource broken = mock(DataSource.class);
		when(broken.getConnection()).thenThrow(new SQLException("database unavailable"));
		TenantDataSourceRegistry registry = sharedRegistry(broken);
		SqlTenantTableDataAccess access = new SqlTenantTableDataAccess(
				registry, TenantSchemaStrategy.SHARED, List.of(testRegistry()));

		assertThat(access.canErase("acme")).isFalse();
		assertThat(access.uncoveredTables("acme")).containsExactlyInAnyOrder(
				"tenant_users", "tenant_billing_invoice_sequence", "whatsapp_message");
	}

	// -------------------------------------------------------------------------
	// SCHEMA_PER_TENANT
	// -------------------------------------------------------------------------

	@Test
	void schemaPerTenant_readsAndErasesEveryExistingTableWithNoPredicate() throws Exception {
		createSharedTables();
		TenantDataSourceRegistry registry = tenantRegistry("acme", dataSource);
		SqlTenantTableDataAccess access = new SqlTenantTableDataAccess(
				registry, TenantSchemaStrategy.SCHEMA_PER_TENANT, List.of(testRegistry()));

		assertThat(access.uncoveredTables("acme")).isEmpty();
		assertThat(access.canErase("acme")).isTrue();

		Map<String, List<Map<String, Object>>> datasets = access.readDatasets("acme");
		assertThat(datasets.keySet())
				.containsExactly("tenant_users", "tenant_billing_invoice_sequence");
		// The tenant connection is already scoped to the tenant, so all rows are returned.
		assertThat(datasets.get("tenant_users")).hasSize(2);
		assertThat(datasets.get("tenant_billing_invoice_sequence")).hasSize(1);

		int deleted = access.erase("acme");

		assertThat(deleted).isEqualTo(3);
		assertThat(count("tenant_users")).isZero();
		assertThat(count("tenant_billing_invoice_sequence")).isZero();
		verify(registry, never()).getDataSource(null);
	}

	@Test
	void schemaPerTenant_operatorTablesAreReadAndErasedOnThePlatformConnectionWithAPredicate()
			throws Exception {
		// Two databases standing in for two schemas: the tenant connection sees one tenant's rows,
		// the platform connection sees every tenant's operator rows. The operator table must be
		// filtered by tenant there; the tenant-schema table must not be filtered at all.
		DataSource platform = separateDatabase("platform");
		execute(dataSource,
				"CREATE TABLE tenant_users (id BIGINT PRIMARY KEY, user_id VARCHAR(64) NOT NULL, "
						+ "tenant_id VARCHAR(64) NOT NULL, email VARCHAR(128) NOT NULL)",
				"INSERT INTO tenant_users (id, user_id, tenant_id, email) "
						+ "VALUES (1, 'u1', 'acme', 'u1@acme.test')");
		execute(platform,
				"CREATE TABLE audit_entries (id BIGINT PRIMARY KEY, tenant_id VARCHAR(64) NOT NULL, "
						+ "actor VARCHAR(64) NOT NULL)",
				"INSERT INTO audit_entries (id, tenant_id, actor) VALUES (1, 'acme', 'alice')",
				"INSERT INTO audit_entries (id, tenant_id, actor) VALUES (2, 'globex', 'bob')");

		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		when(registry.getDataSource("acme")).thenReturn(dataSource);
		when(registry.getDataSource(null)).thenReturn(platform);
		SqlTenantTableDataAccess access = new SqlTenantTableDataAccess(registry,
				TenantSchemaStrategy.SCHEMA_PER_TENANT, List.of(operatorRegistry()));

		assertThat(access.uncoveredTables("acme")).isEmpty();
		assertThat(access.canErase("acme")).isTrue();

		Map<String, List<Map<String, Object>>> datasets = access.readDatasets("acme");
		assertThat(datasets).containsOnlyKeys("tenant_users", "audit_entries");
		assertThat(datasets.get("tenant_users")).hasSize(1);
		assertThat(datasets.get("audit_entries")).hasSize(1);
		assertThat(datasets.get("audit_entries").get(0))
				.containsEntry("TENANT_ID", "acme")
				.containsEntry("ACTOR", "alice");

		assertThat(access.erase("acme")).isEqualTo(2);
		assertThat(count("tenant_users")).isZero();
		// The other tenant's operator rows are untouched: this is the reason the predicate exists.
		assertThat(count(platform, "audit_entries WHERE tenant_id = 'acme'")).isZero();
		assertThat(count(platform, "audit_entries WHERE tenant_id = 'globex'")).isEqualTo(1);
		assertThat(access.erase("acme")).isZero();
	}

	@Test
	void schemaPerTenant_anOperatorTableThisDeploymentDoesNotHaveIsSkipped() throws Exception {
		DataSource platform = separateDatabase("platform_missing");
		execute(dataSource,
				"CREATE TABLE tenant_users (id BIGINT PRIMARY KEY, user_id VARCHAR(64) NOT NULL, "
						+ "tenant_id VARCHAR(64) NOT NULL, email VARCHAR(128) NOT NULL)",
				"INSERT INTO tenant_users (id, user_id, tenant_id, email) "
						+ "VALUES (1, 'u1', 'acme', 'u1@acme.test')");

		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		when(registry.getDataSource("acme")).thenReturn(dataSource);
		when(registry.getDataSource(null)).thenReturn(platform);
		SqlTenantTableDataAccess access = new SqlTenantTableDataAccess(registry,
				TenantSchemaStrategy.SCHEMA_PER_TENANT, List.of(operatorRegistry()));

		// audit_entries is declared but absent from the platform schema: a module this deployment
		// does not use, not a table that cannot be erased.
		assertThat(access.uncoveredTables("acme")).isEmpty();
		assertThat(access.readDatasets("acme")).containsOnlyKeys("tenant_users");
		assertThat(access.erase("acme")).isEqualTo(1);
	}

	@Test
	void schemaPerTenant_eraseIsIdempotent() throws Exception {
		createSharedTables();
		SqlTenantTableDataAccess access = new SqlTenantTableDataAccess(
				tenantRegistry("acme", dataSource), TenantSchemaStrategy.SCHEMA_PER_TENANT,
				List.of(testRegistry()));

		assertThat(access.erase("acme")).isEqualTo(3);
		assertThat(access.erase("acme")).isZero();
	}

	// -------------------------------------------------------------------------
	// Descriptor merge
	// -------------------------------------------------------------------------

	@Test
	void conflictingDuplicateDescriptors_throw() {
		TenantTableRegistry first = () -> List.of(
				TenantTableDescriptor.of("tenant_users", "tenant_id", "module-a"));
		TenantTableRegistry second = () -> List.of(
				TenantTableDescriptor.of("tenant_users", "org_id", "module-b"));
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);

		assertThatThrownBy(() -> new SqlTenantTableDataAccess(
				registry, TenantSchemaStrategy.SHARED, List.of(first, second)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("tenant_users")
				.hasMessageContaining("tenant_id")
				.hasMessageContaining("org_id");
	}

	@Test
	void identicalDuplicateDescriptors_collapse() {
		TenantTableRegistry first = () -> List.of(
				TenantTableDescriptor.of("tenant_users", "tenant_id", "module-a"),
				TenantTableDescriptor.of("audit_entries", "tenant_id", "module-a"));
		TenantTableRegistry second = () -> List.of(
				TenantTableDescriptor.of("tenant_users", "tenant_id", "module-b"));
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);

		SqlTenantTableDataAccess access = new SqlTenantTableDataAccess(
				registry, TenantSchemaStrategy.SHARED, List.of(first, second));

		assertThat(access.tables())
				.extracting(TenantTableDescriptor::tableName)
				.containsExactly("tenant_users", "audit_entries");
	}

	// -------------------------------------------------------------------------
	// Helpers
	// -------------------------------------------------------------------------

	private void createSharedTables() throws SQLException {
		execute(
				"CREATE TABLE tenant_users (id BIGINT PRIMARY KEY, user_id VARCHAR(64) NOT NULL, "
						+ "tenant_id VARCHAR(64) NOT NULL, email VARCHAR(128) NOT NULL)",
				"CREATE TABLE tenant_billing_invoice_sequence "
						+ "(sequence_key VARCHAR(64) PRIMARY KEY, current_value BIGINT NOT NULL)",
				"INSERT INTO tenant_users (id, user_id, tenant_id, email) "
						+ "VALUES (1, 'u1', 'acme', 'u1@acme.test')",
				"INSERT INTO tenant_users (id, user_id, tenant_id, email) "
						+ "VALUES (2, 'u2', 'globex', 'u2@globex.test')",
				"INSERT INTO tenant_billing_invoice_sequence (sequence_key, current_value) "
						+ "VALUES ('invoice', 42)");
	}

	/** One tenant-schema table and one operator table, to exercise the two connections. */
	private static TenantTableRegistry operatorRegistry() {
		return () -> List.of(
				TenantTableDescriptor.of("tenant_users", "tenant_id", "test"),
				TenantTableDescriptor.platform("audit_entries", "tenant_id", "test"));
	}

	/** Every table the framework registry declares, in declaration order. */
	private static List<TenantTableDescriptor> frameworkTables() {
		List<TenantTableDescriptor> all = new ArrayList<>(FrameworkTenantTables.ALL);
		all.addAll(FrameworkTenantTables.PLATFORM);
		return all;
	}

	private static DataSource separateDatabase(String suffix) {
		JdbcDataSource h2 = new JdbcDataSource();
		h2.setURL("jdbc:h2:mem:tenantdata_" + suffix + "_"
				+ UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1");
		h2.setUser("sa");
		h2.setPassword("");
		return h2;
	}

	private static TenantTableRegistry testRegistry() {
		return () -> List.of(
				TenantTableDescriptor.of("tenant_users", "tenant_id", "test"),
				TenantTableDescriptor.schemaScoped("tenant_billing_invoice_sequence", "test"),
				TenantTableDescriptor.of("whatsapp_message", "tenant_id", "test"));
	}

	private static TenantDataSourceRegistry sharedRegistry(DataSource dataSource) {
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		when(registry.getDataSource(null)).thenReturn(dataSource);
		return registry;
	}

	private static TenantDataSourceRegistry tenantRegistry(String tenantId, DataSource dataSource) {
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		when(registry.getDataSource(tenantId)).thenReturn(dataSource);
		return registry;
	}

	private void execute(String... statements) throws SQLException {
		execute(dataSource, statements);
	}

	private static void execute(DataSource target, String... statements) throws SQLException {
		try (Connection connection = target.getConnection();
				Statement statement = connection.createStatement()) {
			for (String sql : statements) {
				statement.execute(sql);
			}
		}
	}

	private long count(String tableAndPredicate) throws SQLException {
		return count(dataSource, tableAndPredicate);
	}

	private static long count(DataSource target, String tableAndPredicate) throws SQLException {
		try (Connection connection = target.getConnection();
				Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM " + tableAndPredicate)) {
			rs.next();
			return rs.getLong(1);
		}
	}
}
