package com.holonplatform.multitenant.onboarding.config;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import com.holonplatform.multitenant.data.migration.SharedSchemaInitializer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The framework's real tenant-schema scripts, applied to one shared schema by
 * {@link SharedSchemaInitializer} with its default location — the run a {@code SHARED} deployment
 * gets at startup, and the one the operator console depends on.
 *
 * <p>It lives here because {@code tenant-onboarding} is where {@code db/tenant-migration} ships;
 * {@code tenant-data} cannot see those scripts from its own tests.
 */
class SharedSchemaInitializerIntegrationTest {

	private static DataSource emptyDatabase(String name) {
		JdbcDataSource dataSource = new JdbcDataSource();
		dataSource.setURL("jdbc:h2:mem:shared_real_" + name + ";DB_CLOSE_DELAY=-1");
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
	void everyFrameworkTenantTableIsCreatedInTheSharedSchema() throws SQLException {
		DataSource dataSource = emptyDatabase("tables");

		int applied = new SharedSchemaInitializer(dataSource).migrate();

		// The ten shipped tenant scripts, applied once, into the shared schema.
		assertThat(applied).isEqualTo(10);
		// The tables the operator console reads in platform scope.
		assertThat(tableExists(dataSource, "audit_entries")).isTrue();
		assertThat(tableExists(dataSource, "tenant_billing_invoice")).isTrue();
		assertThat(tableExists(dataSource, "tenant_billing_subscription")).isTrue();
		assertThat(tableExists(dataSource, "tenant_quota_usage")).isTrue();
		assertThat(tableExists(dataSource, "tenant_users")).isTrue();
		assertThat(tableExists(dataSource, "user_invitation")).isTrue();
		assertThat(tableExists(dataSource, "job_locks")).isTrue();
		// In its own history, so the shipped versions never land in an application's own history.
		assertThat(tableExists(dataSource, SharedSchemaInitializer.DEFAULT_HISTORY_TABLE)).isTrue();
		assertThat(tableExists(dataSource, "flyway_schema_history")).isFalse();
	}

	@Test
	void aSecondRunAppliesNothing() {
		DataSource dataSource = emptyDatabase("twice");
		SharedSchemaInitializer initializer = new SharedSchemaInitializer(dataSource);

		assertThat(initializer.migrate()).isEqualTo(10);
		assertThat(initializer.migrate()).isZero();
	}
}