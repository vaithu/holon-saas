package com.holonplatform.multitenant.onboarding.internal;

import com.holonplatform.multitenant.data.DatabaseDialect;
import com.holonplatform.multitenant.data.SchemaInitSqlProvider;
import com.holonplatform.multitenant.data.SchemaNameResolver;
import com.holonplatform.multitenant.data.TenantDataSourceRegistry;
import com.holonplatform.multitenant.data.datasource.BoundedTenantDataSourceRegistry;
import com.holonplatform.multitenant.data.datasource.SchemaPerTenantDataSourceProvider;
import com.holonplatform.multitenant.data.migration.TenantSchemaInitializer;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Runs the bundled {@code V1.4__tenant_lifecycle.sql} script through the real provisioning path
 * ({@link TenantSchemaInitializer} + Flyway) against H2, so the table the
 * {@link TenantLifecycleAuditRecorder} writes to is actually verified to exist with the columns
 * that INSERT names. Mirrors {@link TenantBaselineMigrationScriptTest}.
 */
class TenantLifecycleMigrationScriptTest {

	@Test
	void v1_4TenantLifecycleScript_createsTheLifecycleAuditTable_onH2() throws Exception {
		String jdbcUrl = "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";

		SchemaNameResolver schemaNameResolver = SchemaNameResolver.withPrefix("tenant_");
		SchemaInitSqlProvider initSqlProvider = SchemaInitSqlProvider.forDialect(DatabaseDialect.H2);
		SchemaPerTenantDataSourceProvider provider = new SchemaPerTenantDataSourceProvider(
				jdbcUrl, "sa", "", schemaNameResolver, initSqlProvider);

		try (TenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(provider, 10)) {
			TenantSchemaInitializer initializer = new TenantSchemaInitializer(registry, schemaNameResolver);
			initializer.setDialect(DatabaseDialect.H2);
			initializer.setAutoCreateSchema(true);
			// Default migrationLocations already points at the bundled db/tenant-migration scripts.

			assertThatCode(() -> initializer.migrate("acme")).doesNotThrowAnyException();

			try (Connection connection = registry.getDataSource("acme").getConnection();
					Statement statement = connection.createStatement()) {
				// The exact column list the audit recorder INSERTs into.
				try (ResultSet columns = statement.executeQuery("SELECT id, tenant_id, phase, "
						+ "previous_status, new_status, occurred_at, detail FROM tenant_lifecycle_event")) {
					assertThat(columns.next()).isFalse();
				}

				// The identity primary key must generate an id when omitted.
				statement.executeUpdate("INSERT INTO tenant_lifecycle_event "
						+ "(tenant_id, phase, previous_status, new_status, occurred_at) "
						+ "VALUES ('acme', 'TERMINATED', 'SUSPENDED', 'DELETED', CURRENT_TIMESTAMP)");

				try (ResultSet rs = statement.executeQuery(
						"SELECT id, tenant_id, phase, detail FROM tenant_lifecycle_event")) {
					assertThat(rs.next()).isTrue();
					assertThat(rs.getLong("id")).isPositive();
					assertThat(rs.getString("tenant_id")).isEqualTo("acme");
					assertThat(rs.getString("phase")).isEqualTo("TERMINATED");
					assertThat(rs.getString("detail")).isNull();
				}
			}
		}
	}
}
