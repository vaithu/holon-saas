package com.holonplatform.multitenant.data.datasource;

import com.holonplatform.multitenant.data.DatabaseDialect;
import com.holonplatform.multitenant.data.SchemaInitSqlProvider;
import com.holonplatform.multitenant.data.SchemaNameResolver;
import com.holonplatform.multitenant.data.TenantDataSourceRegistry;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.*;

/**
 * Proves the schema-per-tenant isolation contract against a <em>real</em> PostgreSQL server.
 *
 * <h2>Why this cannot be an H2 test</h2>
 * <p>The whole isolation mechanism is one line of connection-init SQL —
 * {@code SET search_path TO "tenant_acme"} — plus the assumption that PostgreSQL resolves
 * unqualified names through {@code search_path} and nothing else. H2 does not implement
 * {@code search_path} the same way (its schema handling is mode-dependent and its identifier
 * folding differs), so an H2 test would prove that the framework's SQL is accepted by H2, not
 * that a tenant's connection can never see another tenant's tables. Only the real engine can
 * show that a table created through tenant A's pool is invisible to tenant B's pool and to the
 * platform/bootstrap connection.
 *
 * <p>Requires a Docker daemon; {@code @Testcontainers(disabledWithoutDocker = true)} skips the
 * class otherwise. Run it for real with {@code mvn -Ppostgres-it verify}, which fails the build
 * when Docker is missing instead of letting the skip pass for coverage.
 */
@Testcontainers(disabledWithoutDocker = true)
class SchemaPerTenantIsolationPostgresTest {

	@Container
	static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine");

	private static SchemaPerTenantDataSourceProvider provider() {
		return new SchemaPerTenantDataSourceProvider(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword(),
				SchemaNameResolver.withPrefix("tenant_"),
				SchemaInitSqlProvider.forDialect(DatabaseDialect.POSTGRESQL));
	}

	@Test
	void tenantPoolsSwitchSchemaOnEveryConnection_andNeverLeakAcrossTenants() throws Exception {
		try (TenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(provider(), 10)) {
			createSchemas(registry);

			DataSource acme = registry.getDataSource("acme");
			DataSource globex = registry.getDataSource("globex");

			execute(acme, "CREATE TABLE it_probe (id INTEGER)");
			execute(acme, "INSERT INTO it_probe (id) VALUES (1)");

			assertThat(currentSchema(acme)).isEqualTo("tenant_acme");
			assertThat(currentSchema(globex)).isEqualTo("tenant_globex");
			assertThat(count(acme, "SELECT COUNT(*) FROM it_probe")).isEqualTo(1);

			// The core guarantee: another tenant's pool cannot see the table at all — not an
			// empty result set, but "relation does not exist".
			assertThatThrownBy(() -> count(globex, "SELECT COUNT(*) FROM it_probe"))
					.isInstanceOf(SQLException.class);

			// ...and neither can the platform/bootstrap connection, which deliberately runs
			// without connection-init SQL.
			assertThatThrownBy(() -> count(registry.getDataSource(null), "SELECT COUNT(*) FROM it_probe"))
					.isInstanceOf(SQLException.class);
			assertThat(currentSchema(registry.getDataSource(null))).isEqualTo("public");

			// connectionInitSql must apply to EVERY physical connection, not just the first one
			// the pool happens to open: hold several at once and check each one.
			try (Connection c1 = acme.getConnection();
					Connection c2 = acme.getConnection();
					Connection c3 = acme.getConnection()) {
				assertThat(currentSchema(c1)).isEqualTo("tenant_acme");
				assertThat(currentSchema(c2)).isEqualTo("tenant_acme");
				assertThat(currentSchema(c3)).isEqualTo("tenant_acme");
			}

			// Repeated lookups hand back the same leased view, not a new pool per call.
			assertThat(registry.getDataSource("acme")).isSameAs(acme);
			assertThat(registry.activeTenantIds()).containsExactlyInAnyOrder("acme", "globex");
		}
	}

	@Test
	void evictedPoolIsReplaced_andTheReplacementStillLandsInTheTenantSchema() throws Exception {
		try (TenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(provider(), 10)) {
			createSchemas(registry);

			DataSource acme = registry.getDataSource("acme");
			execute(acme, "CREATE TABLE it_probe (id INTEGER)");
			execute(acme, "INSERT INTO it_probe (id) VALUES (7)");

			registry.evict("acme");
			assertThat(registry.activeTenantIds()).doesNotContain("acme");

			DataSource reopened = registry.getDataSource("acme");
			assertThat(currentSchema(reopened)).isEqualTo("tenant_acme");
			// The data lives in the schema, not in the pool: evicting a pool must never lose it.
			assertThat(count(reopened, "SELECT COUNT(*) FROM it_probe")).isEqualTo(1);
		}
	}

	// -------------------------------------------------------------------------
	// Helpers
	// -------------------------------------------------------------------------

	private static void createSchemas(TenantDataSourceRegistry registry) throws SQLException {
		// The bootstrap (null-tenant) pool is the one connection that must NOT be schema-switched,
		// so it is the correct place to create the tenant schemas themselves.
		try (Connection connection = registry.getDataSource(null).getConnection();
				Statement statement = connection.createStatement()) {
			statement.execute("CREATE SCHEMA IF NOT EXISTS \"tenant_acme\"");
			statement.execute("CREATE SCHEMA IF NOT EXISTS \"tenant_globex\"");
		}
	}

	private static void execute(DataSource dataSource, String sql) throws SQLException {
		try (Connection connection = dataSource.getConnection();
				Statement statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	private static int count(DataSource dataSource, String sql) throws SQLException {
		try (Connection connection = dataSource.getConnection();
				Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery(sql)) {
			rs.next();
			return rs.getInt(1);
		}
	}

	private static String currentSchema(DataSource dataSource) throws SQLException {
		try (Connection connection = dataSource.getConnection()) {
			return currentSchema(connection);
		}
	}

	private static String currentSchema(Connection connection) throws SQLException {
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT current_schema()")) {
			rs.next();
			return rs.getString(1);
		}
	}

}
