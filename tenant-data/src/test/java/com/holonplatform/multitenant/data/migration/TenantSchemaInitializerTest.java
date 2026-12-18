package com.holonplatform.multitenant.data.migration;

import com.holonplatform.multitenant.data.DatabaseDialect;
import com.holonplatform.multitenant.data.SchemaNameResolver;
import com.holonplatform.multitenant.data.TenantDataSourceRegistry;
import com.holonplatform.multitenant.data.TenantSchemaStrategy;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link TenantSchemaInitializer}, focused on the schema-auto-creation step
 * (the actual Flyway migration behavior is exercised end-to-end elsewhere; a full
 * integration-style {@code migrate()} test would require real migration scripts on the
 * classpath, which this module intentionally has none of).
 */
class TenantSchemaInitializerTest {

	@Test
	void migrate_createsSchemaBeforeRequestingTenantDataSource_whenDialectAndAutoCreateEnabled() throws Exception {
		DataSource bootstrapDs = h2InMemoryDataSource();

		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		when(registry.getDataSource(null)).thenReturn(bootstrapDs);
		// Tenant DataSource creation is expected to fail after schema creation succeeds —
		// irrelevant to this test, which only verifies the schema was created beforehand.
		when(registry.getDataSource("acme")).thenThrow(new RuntimeException("stop here"));

		SchemaNameResolver resolver = tenantId -> "tenant_" + tenantId;

		TenantSchemaInitializer initializer = new TenantSchemaInitializer(registry, resolver);
		initializer.setDialect(DatabaseDialect.H2);
		initializer.setAutoCreateSchema(true);

		assertThatThrownBy(() -> initializer.migrate("acme"))
				.isInstanceOf(TenantMigrationException.class);

		// The schema was created by this failed run, so cleanup drops it and evicts the pool.
		assertThat(schemaExists(bootstrapDs, "tenant_acme")).isFalse();
		verify(registry).evict("acme");
	}

	@Test
	void migrate_flywayFailure_dropsCreatedSchema_andEvictsPool() throws Exception {
		DataSource h2 = h2InMemoryDataSource();
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		when(registry.getDataSource(null)).thenReturn(h2);
		when(registry.getDataSource("fail")).thenReturn(h2);

		TenantSchemaInitializer initializer =
				new TenantSchemaInitializer(registry, tenantId -> "tenant_" + tenantId);
		initializer.setDialect(DatabaseDialect.H2);
		initializer.setAutoCreateSchema(true);
		initializer.setMigrationLocations("classpath:db/broken-migration");

		assertThatThrownBy(() -> initializer.migrate("fail"))
				.isInstanceOf(TenantMigrationException.class);

		verify(registry).evict("fail");
		assertThat(schemaExists(h2, "tenant_fail")).isFalse();
	}

	@Test
	void migrate_flywayFailure_keepsPreexistingSchema_butEvictsPool() throws Exception {
		DataSource h2 = h2InMemoryDataSource();
		try (Connection connection = h2.getConnection();
				Statement statement = connection.createStatement()) {
			statement.execute("CREATE SCHEMA \"tenant_old\"");
		}

		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		when(registry.getDataSource(null)).thenReturn(h2);
		when(registry.getDataSource("old")).thenReturn(h2);

		TenantSchemaInitializer initializer =
				new TenantSchemaInitializer(registry, tenantId -> "tenant_" + tenantId);
		initializer.setDialect(DatabaseDialect.H2);
		initializer.setAutoCreateSchema(true);
		initializer.setMigrationLocations("classpath:db/broken-migration");

		assertThatThrownBy(() -> initializer.migrate("old"))
				.isInstanceOf(TenantMigrationException.class);

		verify(registry).evict("old");
		assertThat(schemaExists(h2, "tenant_old")).isTrue();
	}

	// -------------------------------------------------------------------------
	// DATABASE_PER_TENANT
	// -------------------------------------------------------------------------

	@Test
	void migrate_databasePerTenant_runsFlywayInTenantDefaultSchema_withoutPlatformDdl() throws Exception {
		DataSource tenantDb = h2InMemoryDataSource();
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		when(registry.getDataSource("acme")).thenReturn(tenantDb);

		ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
		ArgumentCaptor<ApplicationEvent> event = ArgumentCaptor.forClass(ApplicationEvent.class);

		TenantSchemaInitializer initializer =
				new TenantSchemaInitializer(registry, tenantId -> "tenant_" + tenantId);
		initializer.setStrategy(TenantSchemaStrategy.DATABASE_PER_TENANT);
		initializer.setDialect(DatabaseDialect.H2);
		// auto-create-schema is deliberately left at its default (true): under
		// DATABASE_PER_TENANT it must not cause DDL on the platform/bootstrap connection.
		initializer.setAutoCreateSchema(true);
		initializer.setMigrationLocations("classpath:db/dbpt-migration");
		initializer.setEventPublisher(publisher);

		initializer.migrate("acme");

		verify(registry, never()).getDataSource(null);
		verify(publisher).publishEvent(event.capture());
		TenantMigrationCompletedEvent completed = (TenantMigrationCompletedEvent) event.getValue();
		assertThat(completed.getSchemaName()).isEqualToIgnoringCase("PUBLIC");
		assertThat(completed.getMigrationsApplied()).isEqualTo(1);
		// Migrated into the tenant database's own default schema, not a schema derived from
		// SchemaNameResolver (which belongs to the schema-per-tenant model).
		assertThat(tableExists(tenantDb, "DBPT_PROBE")).isTrue();
		assertThat(schemaExists(tenantDb, "tenant_acme")).isFalse();
	}

	@Test
	void migrate_databasePerTenant_failure_evictsPoolWithoutPlatformDdl() throws Exception {
		DataSource tenantDb = h2InMemoryDataSource();
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		when(registry.getDataSource("acme")).thenReturn(tenantDb);

		TenantSchemaInitializer initializer =
				new TenantSchemaInitializer(registry, tenantId -> "tenant_" + tenantId);
		initializer.setStrategy(TenantSchemaStrategy.DATABASE_PER_TENANT);
		initializer.setDialect(DatabaseDialect.H2);
		initializer.setAutoCreateSchema(true);
		initializer.setMigrationLocations("classpath:db/broken-migration");

		assertThatThrownBy(() -> initializer.migrate("acme"))
				.isInstanceOf(TenantMigrationException.class);

		verify(registry).evict("acme");
		verify(registry, never()).getDataSource(null);
		assertThat(schemaExists(tenantDb, "tenant_acme")).isFalse();
	}

	@Test
	void dropSchema_databasePerTenant_evictsOnly_andNeverRunsPlatformDdl() throws Exception {
		DataSource platformDb = h2InMemoryDataSource();
		try (Connection connection = platformDb.getConnection();
				Statement statement = connection.createStatement()) {
			statement.execute("CREATE SCHEMA \"tenant_acme\"");
		}
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		when(registry.getDataSource(null)).thenReturn(platformDb);

		TenantSchemaInitializer initializer =
				new TenantSchemaInitializer(registry, tenantId -> "tenant_" + tenantId);
		initializer.setStrategy(TenantSchemaStrategy.DATABASE_PER_TENANT);
		initializer.setDialect(DatabaseDialect.H2);

		initializer.dropSchema("acme");

		verify(registry).evict("acme");
		verify(registry, never()).getDataSource(any());
		// A schema with the same name in the platform database must be left untouched.
		assertThat(schemaExists(platformDb, "tenant_acme")).isTrue();
	}

	// -------------------------------------------------------------------------
	// SHARED
	// -------------------------------------------------------------------------

	@Test
	void dropSchema_shared_evictsOnly_andNeverRunsDdl() throws Exception {
		DataSource platformDb = h2InMemoryDataSource();
		try (Connection connection = platformDb.getConnection();
				Statement statement = connection.createStatement()) {
			statement.execute("CREATE SCHEMA \"tenant_acme\"");
		}
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		when(registry.getDataSource(null)).thenReturn(platformDb);

		TenantSchemaInitializer initializer =
				new TenantSchemaInitializer(registry, tenantId -> "tenant_" + tenantId);
		initializer.setStrategy(TenantSchemaStrategy.SHARED);
		initializer.setDialect(DatabaseDialect.H2);

		initializer.dropSchema("acme");

		verify(registry).evict("acme");
		// No connection at all: under SHARED a DROP SCHEMA would erase nothing the tenant owns,
		// while a schema that merely carries a tenant name would be destroyed for everyone.
		verify(registry, never()).getDataSource(any());
		assertThat(schemaExists(platformDb, "tenant_acme")).isTrue();
	}

	@Test
	void migrate_shared_provisionsNothing_andNeverTouchesTheRegistry() throws Exception {
		DataSource platformDb = h2InMemoryDataSource();
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		when(registry.getDataSource(null)).thenReturn(platformDb);

		TenantSchemaInitializer initializer =
				new TenantSchemaInitializer(registry, tenantId -> "tenant_" + tenantId);
		initializer.setStrategy(TenantSchemaStrategy.SHARED);
		initializer.setDialect(DatabaseDialect.H2);
		// Both left at their defaults on purpose: under SHARED neither may cause DDL, a tenant
		// pool or a Flyway run.
		initializer.setAutoCreateSchema(true);

		initializer.migrate("acme");

		// No bootstrap connection, no per-tenant pool, no eviction: nothing was provisioned.
		verifyNoInteractions(registry);
		assertThat(schemaExists(platformDb, "tenant_acme")).isFalse();
	}

	@Test
	void canDropSchema_isTrueOnlyForSchemaPerTenant() {
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		TenantSchemaInitializer initializer =
				new TenantSchemaInitializer(registry, tenantId -> "tenant_" + tenantId);

		// Hand-constructed instances keep the historical default strategy.
		assertThat(initializer.canDropSchema()).isTrue();

		initializer.setStrategy(TenantSchemaStrategy.DATABASE_PER_TENANT);
		assertThat(initializer.canDropSchema()).isFalse();

		initializer.setStrategy(TenantSchemaStrategy.SHARED);
		assertThat(initializer.canDropSchema()).isFalse();

		initializer.setStrategy(TenantSchemaStrategy.SCHEMA_PER_TENANT);
		assertThat(initializer.canDropSchema()).isTrue();
	}

	@Test
	void migrateAll_withoutProvider_isNoOp_andDoesNotUsePoolRegistry() {
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		RecordingInitializer initializer = new RecordingInitializer(registry);

		initializer.migrateAll();

		assertThat(initializer.migrated).isEmpty();
		verifyNoInteractions(registry);
	}

	@Test
	void migrateAll_usesExplicitList() {
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		RecordingInitializer initializer = new RecordingInitializer(registry);

		initializer.migrateAll(List.of("alpha", "beta"));

		assertThat(initializer.migrated).containsExactly("alpha", "beta");
		verifyNoInteractions(registry);
	}

	@Test
	void migrateAll_usesConfiguredTenantIdProvider() {
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		RecordingInitializer initializer = new RecordingInitializer(registry);
		initializer.setTenantIdProvider(() -> List.of("gamma", "delta"));

		initializer.migrateAll();

		assertThat(initializer.migrated).containsExactly("gamma", "delta");
		verifyNoInteractions(registry);
	}

	static class RecordingInitializer extends TenantSchemaInitializer {
		final List<String> migrated = new ArrayList<>();

		RecordingInitializer(TenantDataSourceRegistry registry) {
			super(registry, tenantId -> "tenant_" + tenantId);
		}

		@Override
		public void migrate(String tenantId) {
			migrated.add(tenantId);
		}
	}

	@Test
	void migrate_doesNotAttemptSchemaCreation_whenDialectNotSet() {
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		when(registry.getDataSource("acme")).thenThrow(new RuntimeException("stop here"));

		SchemaNameResolver resolver = tenantId -> "tenant_" + tenantId;

		TenantSchemaInitializer initializer = new TenantSchemaInitializer(registry, resolver);
		// dialect intentionally left unset

		assertThatThrownBy(() -> initializer.migrate("acme"))
				.isInstanceOf(TenantMigrationException.class);

		// registry.getDataSource(null) (the bootstrap connection) must never be requested
		// when no dialect is configured — nothing to run schema-creation SQL with.
		verify(registry, never()).getDataSource(null);
	}

	@Test
	void migrate_doesNotAttemptSchemaCreation_whenAutoCreateSchemaDisabled() {
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		when(registry.getDataSource("acme")).thenThrow(new RuntimeException("stop here"));

		SchemaNameResolver resolver = tenantId -> "tenant_" + tenantId;

		TenantSchemaInitializer initializer = new TenantSchemaInitializer(registry, resolver);
		initializer.setDialect(DatabaseDialect.H2);
		initializer.setAutoCreateSchema(false);

		assertThatThrownBy(() -> initializer.migrate("acme"))
				.isInstanceOf(TenantMigrationException.class);

		verify(registry, never()).getDataSource(null);
	}

	@Test
	void migrate_doesNotAttemptSchemaCreation_forDialectWithNoCreateSchemaSupport() throws SQLException {
		DataSource bootstrapDs = mock(DataSource.class);
		Statement statement = mock(Statement.class);
		Connection connection = mock(Connection.class);
		when(connection.createStatement()).thenReturn(statement);
		when(bootstrapDs.getConnection()).thenReturn(connection);

		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		when(registry.getDataSource(null)).thenReturn(bootstrapDs);
		when(registry.getDataSource("acme")).thenThrow(new RuntimeException("stop here"));

		SchemaNameResolver resolver = tenantId -> "tenant_" + tenantId;

		TenantSchemaInitializer initializer = new TenantSchemaInitializer(registry, resolver);
		initializer.setDialect(DatabaseDialect.ORACLE); // buildCreateSchemaSql() is always empty
		initializer.setAutoCreateSchema(true);

		assertThatThrownBy(() -> initializer.migrate("acme"))
				.isInstanceOf(TenantMigrationException.class);

		verify(statement, never()).execute(anyString());
	}

	// -------------------------------------------------------------------------
	// Helpers
	// -------------------------------------------------------------------------

	private static DataSource h2InMemoryDataSource() {
		JdbcDataSource ds = new JdbcDataSource();
		ds.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
		ds.setUser("sa");
		ds.setPassword("");
		return ds;
	}

	private static boolean tableExists(DataSource dataSource, String tableName) throws SQLException {
		try (Connection connection = dataSource.getConnection();
				ResultSet rs = connection.getMetaData().getTables(null, null, tableName, null)) {
			return rs.next();
		}
	}

	private static boolean schemaExists(DataSource dataSource, String schemaName) throws SQLException {
		try (Connection connection = dataSource.getConnection();
				ResultSet rs = connection.getMetaData().getSchemas()) {
			while (rs.next()) {
				if (schemaName.equalsIgnoreCase(rs.getString("TABLE_SCHEM"))) {
					return true;
				}
			}
		}
		return false;
	}
}
