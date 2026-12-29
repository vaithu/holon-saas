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
 * The shared-schema run of the framework's tenant migrations, against a real database: an empty
 * schema, a schema that already holds application tables, a second run, the switched-off case and
 * the supplier contract. The shipped scripts themselves are exercised by
 * {@code SharedSchemaInitializerIntegrationTest} in {@code tenant-onboarding}, which has them on its
 * classpath.
 */
class SharedSchemaInitializerTest {

	private static final String TEST_LOCATION = "classpath:db/shared-migration-test";

	private static DataSource emptyDatabase(String name) {
		JdbcDataSource dataSource = new JdbcDataSource();
		dataSource.setURL("jdbc:h2:mem:shared_" + name + ";DB_CLOSE_DELAY=-1");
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

	private static SharedSchemaInitializer initializer(DataSource dataSource) {
		SharedSchemaInitializer initializer = new SharedSchemaInitializer(dataSource);
		initializer.setMigrationLocations(TEST_LOCATION);
		return initializer;
	}

	@Test
	void theDefaultLocationIsTheFrameworkTenantScripts() {
		assertThat(SharedSchemaInitializer.DEFAULT_LOCATION).isEqualTo("classpath:db/tenant-migration");
		assertThat(SharedSchemaInitializer.DEFAULT_HISTORY_TABLE).isEqualTo("tenant_shared_schema_history");
	}

	@Test
	void anEmptySchemaGetsTheMigratedTablesAndItsOwnHistory() throws SQLException {
		DataSource dataSource = emptyDatabase("empty");

		int applied = initializer(dataSource).migrate();

		assertThat(applied).isEqualTo(1);
		assertThat(tableExists(dataSource, "shared_test_table")).isTrue();
		assertThat(tableExists(dataSource, SharedSchemaInitializer.DEFAULT_HISTORY_TABLE)).isTrue();
	}

	@Test
	void aSecondRunAppliesNothing() throws SQLException {
		DataSource dataSource = emptyDatabase("twice");
		SharedSchemaInitializer initializer = initializer(dataSource);

		assertThat(initializer.migrate()).isEqualTo(1);
		assertThat(initializer.migrate()).isZero();
	}

	@Test
	void aSchemaThatAlreadyHoldsApplicationTablesIsBaselinedAndStillMigrated() throws SQLException {
		DataSource dataSource = emptyDatabase("existing");
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			statement.execute("CREATE TABLE my_app_table (id BIGINT PRIMARY KEY)");
		}

		int applied = initializer(dataSource).migrate();

		// Baselined at 0, so the framework's own scripts are still applied on top of the existing schema.
		assertThat(applied).isEqualTo(1);
		assertThat(tableExists(dataSource, "shared_test_table")).isTrue();
		assertThat(tableExists(dataSource, "my_app_table")).isTrue();
	}

	@Test
	void aDisabledInitializerCreatesNothingAndNeverAsksForTheDataSource() throws SQLException {
		DataSource dataSource = emptyDatabase("disabled");
		AtomicInteger asked = new AtomicInteger();
		SharedSchemaInitializer initializer = new SharedSchemaInitializer(() -> {
			asked.incrementAndGet();
			return dataSource;
		});
		initializer.setMigrationLocations(TEST_LOCATION);
		initializer.setEnabled(false);

		assertThat(initializer.migrate()).isZero();
		assertThat(asked.get()).isZero();
		assertThat(tableExists(dataSource, "shared_test_table")).isFalse();
	}

	@Test
	void aSupplierThatReturnsNullFailsWithAnExplanation() {
		SharedSchemaInitializer initializer = new SharedSchemaInitializer(() -> null);
		initializer.setMigrationLocations(TEST_LOCATION);

		assertThatThrownBy(initializer::migrate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("shared DataSource supplier returned null");
	}
}