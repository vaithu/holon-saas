package com.holonplatform.multitenant.data.internal;

import com.holonplatform.multitenant.data.TenantDataSourceRegistry;
import com.holonplatform.multitenant.data.migration.TenantMigrationException;
import com.holonplatform.multitenant.data.migration.TenantSchemaInitializer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Tests for {@link TenantMigrationHealthIndicator}.
 */
class TenantMigrationHealthIndicatorTest {

	private static TenantSchemaInitializer initializer(TenantDataSourceRegistry registry) {
		return new TenantSchemaInitializer(registry, tenantId -> "tenant_" + tenantId);
	}

	@Test
	void reportsUp_withZeroCounters_beforeAnyMigration() {
		Health health = new TenantMigrationHealthIndicator(initializer(mock(TenantDataSourceRegistry.class)))
				.health();

		assertThat(health.getStatus()).isEqualTo(Status.UP);
		assertThat(health.getDetails())
				.containsEntry("migrated", 0L)
				.containsEntry("failed", 0L)
				.containsEntry("skippedShared", 0L);
		assertThat(health.getDetails()).doesNotContainKey("lastFailureTenantId");
	}

	@Test
	void aFailedTenantMigration_isReportedAsDetail_butDoesNotMakeTheInstanceUnhealthy() {
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		when(registry.getDataSource("acme")).thenThrow(new IllegalStateException("no database"));
		TenantSchemaInitializer initializer = initializer(registry);

		assertThatThrownBy(() -> initializer.migrate("acme"))
				.isInstanceOf(TenantMigrationException.class);

		Health health = new TenantMigrationHealthIndicator(initializer).health();

		// One tenant's schema is broken; the instance keeps serving every other tenant, so this
		// must not take it out of rotation.
		assertThat(health.getStatus()).isEqualTo(Status.UP);
		assertThat(health.getDetails())
				.containsEntry("failed", 1L)
				.containsEntry("lastFailureTenantId", "acme");
		assertThat(health.getDetails().get("lastFailureMessage").toString()).contains("no database");
	}

	@Test
	void reportsDown_whenTheMigrationStateCannotBeRead() {
		TenantSchemaInitializer initializer = mock(TenantSchemaInitializer.class);
		when(initializer.migrationStatus()).thenThrow(new IllegalStateException("boom"));

		Health health = new TenantMigrationHealthIndicator(initializer).health();

		assertThat(health.getStatus()).isEqualTo(Status.DOWN);
		assertThat(health.getDetails().get("error").toString()).contains("boom");
	}
}
