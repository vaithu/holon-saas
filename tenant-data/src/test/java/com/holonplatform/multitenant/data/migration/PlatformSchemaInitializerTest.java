package com.holonplatform.multitenant.data.migration;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The platform-schema migrations, applied against a real database: an empty schema, a schema that
 * already holds application tables, a second run, and the switched-off case.
 */
class PlatformSchemaInitializerTest {

	private static DataSource emptyDatabase(String name) {
		JdbcDataSource dataSource = new JdbcDataSource();
		dataSource.setURL("jdbc:h2:mem:platform_" + name + ";DB_CLOSE_DELAY=-1");
		dataSource.setUser("sa");
		dataSource.setPassword("");
		return dataSource;
	}

	private static boolean tableExists(DataSource dataSource, String table) throws SQLException {
		try (Connection connection = dataSource.getConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("SELECT count(*) FROM information_schema.tables "
						+ "WHERE table_schema = 'PUBLIC' AND upper(table_name) = '" + table.toUpperCase() + "'")) {
			rows.next();
			return rows.getInt(1) == 1;
		}
	}

	@Test
	void anEmptySchemaGetsTheFrameworkTablesAndItsOwnHistory() throws SQLException {
		DataSource dataSource = emptyDatabase("empty");

		int applied = new PlatformSchemaInitializer(dataSource).migrate();

		// V1 creates the framework's own platform tables, V2 the operator tables (audit, billing,
		// quota) that used to be created once per tenant schema.
		assertThat(applied).isEqualTo(2);
		assertThat(tableExists(dataSource, "job_locks")).isTrue();
		assertThat(tableExists(dataSource, "tenant_job_run")).isTrue();
		assertThat(tableExists(dataSource, "audit_entries")).isTrue();
		assertThat(tableExists(dataSource, "tenant_quota_usage")).isTrue();
		assertThat(tableExists(dataSource, "tenant_billing_invoice")).isTrue();
		assertThat(tableExists(dataSource, PlatformSchemaInitializer.DEFAULT_HISTORY_TABLE)).isTrue();
	}

	@Test
	void aSecondRunAppliesNothing() throws SQLException {
		DataSource dataSource = emptyDatabase("twice");
		PlatformSchemaInitializer initializer = new PlatformSchemaInitializer(dataSource);

		assertThat(initializer.migrate()).isEqualTo(2);
		assertThat(initializer.migrate()).isZero();
	}

	@Test
	void aSchemaThatAlreadyHoldsApplicationTablesIsBaselinedAndStillMigrated() throws SQLException {
		DataSource dataSource = emptyDatabase("existing");
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			statement.execute("CREATE TABLE my_app_table (id BIGINT PRIMARY KEY)");
		}

		int applied = new PlatformSchemaInitializer(dataSource).migrate();

		// Baselined at 0, so the framework's own scripts are still applied on top of the existing schema.
		assertThat(applied).isEqualTo(2);
		assertThat(tableExists(dataSource, "job_locks")).isTrue();
		assertThat(tableExists(dataSource, "my_app_table")).isTrue();
	}

	@Test
	void aDisabledInitializerNeverAsksForThePlatformDataSource() throws SQLException {
		DataSource dataSource = emptyDatabase("supplier_disabled");
		AtomicInteger asked = new AtomicInteger();
		PlatformSchemaInitializer initializer = new PlatformSchemaInitializer(() -> {
			asked.incrementAndGet();
			return dataSource;
		});
		initializer.setEnabled(false);

		assertThat(initializer.migrate()).isZero();

		// The point of the supplier constructor: an initializer that is switched off must not open
		// the platform pool as a side effect of existing.
		assertThat(asked.get()).isZero();
		assertThat(tableExists(dataSource, "job_locks")).isFalse();
	}

	@Test
	void aSupplierIsAskedOncePerMigration() throws SQLException {
		DataSource dataSource = emptyDatabase("supplier_enabled");
		AtomicInteger asked = new AtomicInteger();
		PlatformSchemaInitializer initializer = new PlatformSchemaInitializer(() -> {
			asked.incrementAndGet();
			return dataSource;
		});

		assertThat(initializer.migrate()).isEqualTo(2);
		assertThat(initializer.migrate()).isZero();
		assertThat(asked.get()).isEqualTo(2);
	}

	@Test
	void aSupplierThatReturnsNullFailsWithAnExplanation() {
		PlatformSchemaInitializer initializer = new PlatformSchemaInitializer(() -> null);

		assertThatThrownBy(initializer::migrate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("platform DataSource supplier returned null");
	}

	@Test
	void disabledCreatesNothing() throws SQLException {
		DataSource dataSource = emptyDatabase("disabled");
		PlatformSchemaInitializer initializer = new PlatformSchemaInitializer(dataSource);
		initializer.setEnabled(false);

		assertThat(initializer.migrate()).isZero();
		assertThat(tableExists(dataSource, "job_locks")).isFalse();
	}
}
