package com.holonplatform.multitenant.onboarding.internal;

import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.data.DatabaseDialect;
import com.holonplatform.multitenant.data.SchemaInitSqlProvider;
import com.holonplatform.multitenant.data.SchemaNameResolver;
import com.holonplatform.multitenant.data.TenantDataSourceRegistry;
import com.holonplatform.multitenant.data.datasource.BoundedTenantDataSourceRegistry;
import com.holonplatform.multitenant.data.datasource.SchemaPerTenantDataSourceProvider;
import com.holonplatform.multitenant.data.migration.TenantSchemaInitializer;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleEvent;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests {@link TenantLifecycleAuditRecorder} against a migrated tenant schema (H2 + Flyway), so
 * the INSERT it issues is checked against the real {@code tenant_lifecycle_event} columns rather
 * than a guess.
 */
class TenantLifecycleAuditRecorderTest {

	@Test
	void writesLifecycleEventIntoTheTenantSchema() throws Exception {
		String jdbcUrl = "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
		SchemaNameResolver schemaNameResolver = SchemaNameResolver.withPrefix("tenant_");
		SchemaPerTenantDataSourceProvider provider = new SchemaPerTenantDataSourceProvider(
				jdbcUrl, "sa", "", schemaNameResolver, SchemaInitSqlProvider.forDialect(DatabaseDialect.H2));

		try (TenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(provider, 10)) {
			TenantSchemaInitializer initializer = new TenantSchemaInitializer(registry, schemaNameResolver);
			initializer.setDialect(DatabaseDialect.H2);
			initializer.setAutoCreateSchema(true);
			initializer.migrate("acme");

			TenantLifecycleAuditRecorder recorder = new TenantLifecycleAuditRecorder(registry);
			recorder.onLifecycleEvent(new TenantLifecycleEvent(this, "acme",
					TenantLifecycleEvent.Phase.SUSPENDED, TenantStatus.ACTIVE, TenantStatus.SUSPENDED,
					Map.of("reason", "non-payment")));

			try (Connection connection = registry.getDataSource("acme").getConnection();
					PreparedStatement statement = connection.prepareStatement(
							"SELECT phase, previous_status, new_status, detail, occurred_at "
									+ "FROM tenant_lifecycle_event");
					ResultSet rs = statement.executeQuery()) {
				assertThat(rs.next()).isTrue();
				assertThat(rs.getString("phase")).isEqualTo("SUSPENDED");
				assertThat(rs.getString("previous_status")).isEqualTo("ACTIVE");
				assertThat(rs.getString("new_status")).isEqualTo("SUSPENDED");
				assertThat(rs.getString("detail")).isEqualTo("reason=non-payment");
				assertThat(rs.getTimestamp("occurred_at")).isNotNull();
			}
		}
	}

	@Test
	void recorder_isANoOpWithoutARegistryOrTenantId() {
		TenantLifecycleAuditRecorder withoutRegistry = new TenantLifecycleAuditRecorder(null);

		assertThatCode(() -> withoutRegistry.onLifecycleEvent(new TenantLifecycleEvent(this, "acme",
				TenantLifecycleEvent.Phase.COMPLETED, TenantStatus.DELETED, TenantStatus.DELETED, null)))
				.doesNotThrowAnyException();
		assertThatCode(() -> withoutRegistry.onLifecycleEvent(null)).doesNotThrowAnyException();
	}

	@Test
	void recorder_swallowsSchemaFailures() {
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		when(registry.getDataSource("gone")).thenThrow(new RuntimeException("schema does not exist"));

		TenantLifecycleAuditRecorder recorder = new TenantLifecycleAuditRecorder(registry);

		// A missing audit row must never break the lifecycle transition that produced the event.
		assertThatCode(() -> recorder.onLifecycleEvent(new TenantLifecycleEvent(this, "gone",
				TenantLifecycleEvent.Phase.COMPLETED, TenantStatus.DELETED, TenantStatus.DELETED, Map.of())))
				.doesNotThrowAnyException();
		verify(registry).getDataSource("gone");
	}
}
