package com.holonplatform.multitenant.onboarding.config;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The operator-table move, end to end against a real database: two tenant schemas that both hold
 * an invoice with the <em>same</em> id, moved into one platform schema, with the tenant tables
 * dropped afterwards.
 *
 * <p>The identical invoice id is the point of the test. Invoice numbers come from a per-tenant
 * sequence, so a single-column key would reject the second tenant's row; the platform tables carry
 * {@code TENANT_ID} in the key precisely so this works.
 */
class OperatorTablesMoveIntegrationTest {

	private static final String PLATFORM_SCHEMA = "platform";

	private static final List<String> TENANT_SCHEMAS = List.of("tenant_acme", "tenant_globex");

	/**
	 * A database of its own per test: the tenant schemas keep a Flyway history, and two tests
	 * sharing one database would see each other's applied migrations.
	 */
	private static DataSource database(String name) {
		JdbcDataSource dataSource = new JdbcDataSource();
		dataSource.setURL("jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1");
		dataSource.setUser("sa");
		dataSource.setPassword("");
		return dataSource;
	}

	/** The platform tables the framework creates at startup, before any tenant migration. */
	private static void migratePlatform(DataSource dataSource) {
		Flyway.configure()
				.dataSource(dataSource)
				.schemas(PLATFORM_SCHEMA)
				.locations("classpath:db/platform-migration", "classpath:db/platform-operator-migration")
				.table("tenant_platform_schema_history")
				.baselineOnMigrate(true)
				.baselineVersion("0")
				.load()
				.migrate();
	}

	/** The tenant's own scripts, without the move. */
	private static void migrateTenantWithoutTheMove(DataSource dataSource, String schema) {
		Flyway.configure()
				.dataSource(dataSource)
				.schemas(schema)
				.locations("classpath:db/tenant-migration")
				.table("flyway_schema_history")
				.load()
				.migrate();
	}

	/**
	 * The same history, now with the move script in scope, so Flyway applies only what is new.
	 *
	 * @return how many migrations were applied
	 */
	private static int moveOperatorTables(DataSource dataSource, String schema) {
		return Flyway.configure()
				.dataSource(dataSource)
				.schemas(schema)
				.locations("classpath:db/tenant-migration", "classpath:db/tenant-operator-move")
				.placeholders(Map.of("platformSchema",
						com.holonplatform.multitenant.data.DatabaseDialect.H2.quoteSchemaName(PLATFORM_SCHEMA)))
				.table("flyway_schema_history")
				.load()
				.migrate()
				.migrationsExecuted;
	}

	private static void insertInvoice(DataSource dataSource, String schema, String tenantId, String invoiceId)
			throws SQLException {
		try (Connection connection = dataSource.getConnection();
				PreparedStatement statement = connection.prepareStatement("INSERT INTO \"" + schema
						+ "\".tenant_billing_invoice (INVOICE_ID, TENANT_ID, AMOUNT_DUE, CURRENCY, STATUS, ISSUED_AT)"
						+ " VALUES (?, ?, ?, 'EUR', 'OPEN', ?)")) {
			statement.setString(1, invoiceId);
			statement.setString(2, tenantId);
			statement.setBigDecimal(3, new java.math.BigDecimal("10.00"));
			statement.setTimestamp(4, Timestamp.from(Instant.now()));
			statement.executeUpdate();
		}
	}

	private static void insertAuditEntry(DataSource dataSource, String schema, String tenantId) throws SQLException {
		try (Connection connection = dataSource.getConnection();
				PreparedStatement statement = connection.prepareStatement("INSERT INTO \"" + schema
						+ "\".audit_entries (tenant_id, action, actor, severity, created_at)"
						+ " VALUES (?, 'TENANT_SUSPENDED', 'operator', 'WARNING', ?)")) {
			statement.setString(1, tenantId);
			statement.setTimestamp(2, Timestamp.from(Instant.now()));
			statement.executeUpdate();
		}
	}

	private static int count(DataSource dataSource, String sql) throws SQLException {
		try (Connection connection = dataSource.getConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery(sql)) {
			rows.next();
			return rows.getInt(1);
		}
	}

	private static boolean tableExists(DataSource dataSource, String schema, String table) throws SQLException {
		try (Connection connection = dataSource.getConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("SELECT count(*) FROM information_schema.tables "
						+ "WHERE upper(table_schema) = '" + schema.toUpperCase() + "' AND upper(table_name) = '"
						+ table.toUpperCase() + "'")) {
			rows.next();
			return rows.getInt(1) == 1;
		}
	}

	@Test
	void twoTenantsWithTheSameInvoiceIdBothLandInThePlatformSchema() throws SQLException {
		DataSource dataSource = database("operator_move_collision");
		migratePlatform(dataSource);
		for (String schema : TENANT_SCHEMAS) {
			migrateTenantWithoutTheMove(dataSource, schema);
		}

		// Both tenants have already issued their first invoice, so both hold INV-000001.
		insertInvoice(dataSource, "tenant_acme", "acme", "INV-000001");
		insertInvoice(dataSource, "tenant_globex", "globex", "INV-000001");
		insertAuditEntry(dataSource, "tenant_acme", "acme");
		insertAuditEntry(dataSource, "tenant_globex", "globex");

		for (String schema : TENANT_SCHEMAS) {
			moveOperatorTables(dataSource, schema);
		}

		// Both invoices are in the platform schema; a single-column key would have refused the
		// second one.
		assertThat(count(dataSource, "SELECT count(*) FROM \"" + PLATFORM_SCHEMA + "\".tenant_billing_invoice"))
				.isEqualTo(2);
		assertThat(count(dataSource, "SELECT count(*) FROM \"" + PLATFORM_SCHEMA
				+ "\".tenant_billing_invoice WHERE TENANT_ID = 'globex' AND INVOICE_ID = 'INV-000001'")).isEqualTo(1);
		assertThat(count(dataSource, "SELECT count(*) FROM \"" + PLATFORM_SCHEMA + "\".audit_entries")).isEqualTo(2);

		// And the tenant copies are gone.
		for (String schema : TENANT_SCHEMAS) {
			assertThat(tableExists(dataSource, schema, "tenant_billing_invoice")).isFalse();
			assertThat(tableExists(dataSource, schema, "audit_entries")).isFalse();
			assertThat(tableExists(dataSource, schema, "tenant_quota_usage")).isFalse();
			// The numbering counter is per tenant by design and stays where it is.
			assertThat(tableExists(dataSource, schema, "tenant_billing_invoice_sequence")).isTrue();
			// Identity and permissions are tenant data and never moved.
			assertThat(tableExists(dataSource, schema, "tenant_users")).isTrue();
		}
	}

	@Test
	void theMoveIsRecordedInTheTenantHistoryAndNeverRunsTwice() throws SQLException {
		DataSource dataSource = database("operator_move_rerun");
		migratePlatform(dataSource);
		migrateTenantWithoutTheMove(dataSource, "tenant_acme");
		insertInvoice(dataSource, "tenant_acme", "acme", "INV-000001");
		moveOperatorTables(dataSource, "tenant_acme");

		// The move is in the tenant schema's own Flyway history, so a restart applies nothing:
		// the operator tables are not copied a second time and nothing is dropped twice.
		assertThat(moveOperatorTables(dataSource, "tenant_acme")).isZero();

		assertThat(count(dataSource, "SELECT count(*) FROM \"" + PLATFORM_SCHEMA + "\".tenant_billing_invoice"))
				.isEqualTo(1);
	}
}
