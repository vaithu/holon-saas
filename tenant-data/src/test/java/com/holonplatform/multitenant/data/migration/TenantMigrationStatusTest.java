package com.holonplatform.multitenant.data.migration;

import com.holonplatform.multitenant.data.DatabaseDialect;
import com.holonplatform.multitenant.data.TenantDataSourceRegistry;
import com.holonplatform.multitenant.data.TenantSchemaStrategy;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Tests for the migration state {@link TenantSchemaInitializer} records for health checks and
 * diagnostics.
 */
class TenantMigrationStatusTest {

	@Test
	void status_isEmpty_beforeAnythingHasRun() {
		TenantSchemaInitializer initializer = new TenantSchemaInitializer(
				mock(TenantDataSourceRegistry.class), tenantId -> "tenant_" + tenantId);

		assertThat(initializer.migrationStatus()).isEqualTo(TenantMigrationStatus.empty());
	}

	@Test
	void sharedStrategy_isRecordedAsASkip() {
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		TenantSchemaInitializer initializer = new TenantSchemaInitializer(registry, id -> "tenant_" + id);
		initializer.setStrategy(TenantSchemaStrategy.SHARED);

		initializer.migrate("acme");

		TenantMigrationStatus status = initializer.migrationStatus();
		assertThat(status.skippedShared()).isEqualTo(1);
		assertThat(status.migrated()).isZero();
		assertThat(status.failed()).isZero();
		verifyNoInteractions(registry);
	}

	@Test
	void aFailedMigration_isRecordedWithItsTenantAndCause() {
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		when(registry.getDataSource("acme")).thenThrow(new IllegalStateException("no database"));
		TenantSchemaInitializer initializer = new TenantSchemaInitializer(registry, id -> "tenant_" + id);

		assertThatThrownBy(() -> initializer.migrate("acme"))
				.isInstanceOf(TenantMigrationException.class);

		TenantMigrationStatus status = initializer.migrationStatus();
		assertThat(status.failed()).isEqualTo(1);
		assertThat(status.migrated()).isZero();
		assertThat(status.lastFailureTenantId()).isEqualTo("acme");
		assertThat(status.lastFailureAt()).isNotNull();
		assertThat(status.lastFailureMessage()).contains("IllegalStateException").contains("no database");
	}

	@Test
	void aSuccessfulMigration_isRecorded() {
		DataSource tenantDb = h2InMemoryDataSource();
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		when(registry.getDataSource("acme")).thenReturn(tenantDb);

		TenantSchemaInitializer initializer = new TenantSchemaInitializer(registry, id -> "tenant_" + id);
		initializer.setStrategy(TenantSchemaStrategy.DATABASE_PER_TENANT);
		initializer.setDialect(DatabaseDialect.H2);
		initializer.setMigrationLocations("classpath:db/dbpt-migration");

		initializer.migrate("acme");

		TenantMigrationStatus status = initializer.migrationStatus();
		assertThat(status.migrated()).isEqualTo(1);
		assertThat(status.failed()).isZero();
		assertThat(status.lastSuccessTenantId()).isEqualTo("acme");
		assertThat(status.lastSuccessAt()).isNotNull();
	}

	@Test
	void status_recordsAreImmutableSnapshots() {
		Instant now = Instant.now();
		TenantMigrationStatus empty = TenantMigrationStatus.empty();

		TenantMigrationStatus afterSuccess = empty.withSuccess("acme", now);
		TenantMigrationStatus afterFailure = afterSuccess.withFailure("beta", "boom", now);
		TenantMigrationStatus afterSkip = afterFailure.withSkippedShared();

		assertThat(empty.migrated()).isZero();
		assertThat(afterSuccess.migrated()).isEqualTo(1);
		assertThat(afterFailure.failed()).isEqualTo(1);
		assertThat(afterFailure.lastSuccessTenantId()).isEqualTo("acme");
		assertThat(afterFailure.lastFailureTenantId()).isEqualTo("beta");
		assertThat(afterSkip.skippedShared()).isEqualTo(1);
		assertThat(afterSkip.lastFailureMessage()).isEqualTo("boom");
	}

	private static DataSource h2InMemoryDataSource() {
		JdbcDataSource ds = new JdbcDataSource();
		ds.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
		ds.setUser("sa");
		ds.setPassword("");
		return ds;
	}
}
