package com.holonplatform.multitenant.data.config;

import com.holonplatform.jdbc.TenantDataSourceProvider;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.data.SchemaInitSqlProvider;
import com.holonplatform.multitenant.data.SchemaNameResolver;
import com.holonplatform.multitenant.data.TenantDataSourceRegistry;
import com.holonplatform.multitenant.data.TenantPoolRegistryStatus;
import com.holonplatform.multitenant.data.TenantSchemaStrategy;
import com.holonplatform.multitenant.data.datasource.BoundedTenantDataSourceRegistry;
import com.holonplatform.multitenant.data.internal.TenantMigrationHealthIndicator;
import com.holonplatform.multitenant.data.internal.TenantPoolRegistryHealthIndicator;
import com.holonplatform.multitenant.data.datasource.SchemaPerTenantDataSourceProvider;
import com.holonplatform.multitenant.data.datasource.TenantAwareDataSource;
import com.holonplatform.multitenant.data.migration.PlatformSchemaInitializer;
import com.holonplatform.multitenant.data.migration.SharedSchemaInitializer;
import com.holonplatform.multitenant.data.migration.TenantSchemaInitializer;
import com.holonplatform.multitenant.lifecycle.FrameworkTenantTables;
import com.holonplatform.multitenant.lifecycle.TenantTableDataAccess;
import com.holonplatform.multitenant.lifecycle.TenantTableDescriptor;
import com.holonplatform.multitenant.lifecycle.TenantTableRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

/**
 * Integration tests for {@link TenantDataAutoConfiguration}.
 */
class TenantDataAutoConfigurationTest {

	private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
			.withConfiguration(AutoConfigurations.of(TenantDataAutoConfiguration.class,
					TenantDataHealthAutoConfiguration.class));

	// -------------------------------------------------------------------------
	// SchemaNameResolver
	// -------------------------------------------------------------------------

	@Test
	void autoConfig_registersSchemaNameResolver_withDefaultPrefix() {
		contextRunner.run(ctx -> {
			assertThat(ctx).hasSingleBean(SchemaNameResolver.class);
			SchemaNameResolver resolver = ctx.getBean(SchemaNameResolver.class);
			assertThat(resolver.resolveSchema("acme")).isEqualTo("tenant_acme");
		});
	}

	@Test
	void autoConfig_respectsCustomSchemaPrefix() {
		contextRunner
				.withPropertyValues("holon.tenant.data.schema-prefix=t_",
						"holon.tenant.data.schema-suffix=_db")
				.run(ctx -> {
					SchemaNameResolver resolver = ctx.getBean(SchemaNameResolver.class);
					assertThat(resolver.resolveSchema("acme")).isEqualTo("t_acme_db");
				});
	}

	@Test
	void autoConfig_respectsCustomSchemaNameResolverBean() {
		contextRunner
				.withUserConfiguration(CustomResolverConfig.class)
				.run(ctx -> {
					SchemaNameResolver resolver = ctx.getBean(SchemaNameResolver.class);
					assertThat(resolver.resolveSchema("acme")).isEqualTo("fixed_schema");
				});
	}

	// -------------------------------------------------------------------------
	// SchemaInitSqlProvider
	// -------------------------------------------------------------------------

	@Test
	void autoConfig_registersPostgresqlInitSqlByDefault() {
		contextRunner.run(ctx -> {
			assertThat(ctx).hasSingleBean(SchemaInitSqlProvider.class);
			SchemaInitSqlProvider provider = ctx.getBean(SchemaInitSqlProvider.class);
			assertThat(provider.buildInitSql("tenant_acme"))
					.isEqualTo("SET search_path TO \"tenant_acme\"");
		});
	}

	// -------------------------------------------------------------------------
	// TenantDataSourceRegistry (only with TenantDataSourceProvider)
	// -------------------------------------------------------------------------

	@Test
	void autoConfig_doesNotCreateRegistry_withoutProvider() {
		contextRunner.run(ctx ->
				assertThat(ctx).doesNotHaveBean(TenantDataSourceRegistry.class));
	}

	@Test
	void autoConfig_createsRegistry_whenProviderPresent() {
		contextRunner
				.withUserConfiguration(ProviderConfig.class)
				.run(ctx -> {
					assertThat(ctx).hasSingleBean(TenantDataSourceRegistry.class);
					assertThat(ctx.getBean(TenantDataSourceRegistry.class))
							.isInstanceOf(BoundedTenantDataSourceRegistry.class);
				});
	}

	@Test
	void autoConfig_maxPools_isConfigurable() {
		contextRunner
				.withUserConfiguration(ProviderConfig.class)
				.withPropertyValues("holon.tenant.data.max-pools=50")
				.run(ctx -> {
					// Registry is created with the configured max size
					assertThat(ctx).hasSingleBean(TenantDataSourceRegistry.class);
				});
	}

	@Test
	void autoConfig_enforcesTheConnectionBudgetFromProperties() {
		contextRunner
				.withUserConfiguration(ProviderConfig.class)
				.withPropertyValues("holon.tenant.data.max-pools=10",
						"holon.tenant.data.pool-max-size=5",
						"holon.tenant.data.max-total-connections=20")
				.run(ctx -> {
					TenantPoolRegistryStatus status = ctx.getBean(TenantDataSourceRegistry.class).status();
					assertThat(status.maxPools()).isEqualTo(10);
					assertThat(status.maxConnectionsPerPool()).isEqualTo(5);
					assertThat(status.maxTotalConnections()).isEqualTo(20L);
					assertThat(status.budgetEnforced()).isTrue();
					assertThat(status.budgetPools()).isEqualTo(4L);
				});
	}

	// -------------------------------------------------------------------------
	// Health indicators (optional, only when Spring Boot's health API is present)
	// -------------------------------------------------------------------------

	@Test
	void autoConfig_registersHealthIndicators_whenRegistryPresent() {
		contextRunner
				.withUserConfiguration(ProviderConfig.class)
				.run(ctx -> {
					assertThat(ctx).hasSingleBean(TenantPoolRegistryHealthIndicator.class);
					assertThat(ctx).hasSingleBean(TenantMigrationHealthIndicator.class);
				});
	}

	@Test
	void autoConfig_registersNoHealthIndicators_withoutRegistry() {
		contextRunner.run(ctx -> {
			assertThat(ctx).doesNotHaveBean(TenantPoolRegistryHealthIndicator.class);
			assertThat(ctx).doesNotHaveBean(TenantMigrationHealthIndicator.class);
		});
	}

	// -------------------------------------------------------------------------
	// TenantTableDataAccess
	// -------------------------------------------------------------------------

	@Test
	void autoConfig_doesNotRegisterTenantTableDataAccess_withoutRegistry() {
		contextRunner.run(ctx ->
				assertThat(ctx).doesNotHaveBean(TenantTableDataAccess.class));
	}

	@Test
	void autoConfig_registersTenantTableDataAccess_withFrameworkTablesByDefault() {
		contextRunner
				.withUserConfiguration(ProviderConfig.class)
				.run(ctx -> {
					assertThat(ctx).hasSingleBean(TenantTableDataAccess.class);
					assertThat(ctx.getBean(TenantTableDataAccess.class).tables())
							.isEqualTo(FrameworkTenantTables.ALL);
				});
	}

	@Test
	void autoConfig_tenantTableDataAccess_usesApplicationRegistryBeansWhenPresent() {
		contextRunner
				.withUserConfiguration(ProviderConfig.class, CustomTenantTableRegistryConfig.class)
				.run(ctx -> assertThat(ctx.getBean(TenantTableDataAccess.class).tables())
						.extracting(TenantTableDescriptor::tableName)
						.containsExactly("crm_account"));
	}

	// -------------------------------------------------------------------------
	// TenantSchemaInitializer (Flyway-based migration, replaces old TenantSchemaCreator)
	// -------------------------------------------------------------------------

	@Test
	void autoConfig_doesNotRegisterSchemaInitializer_withoutRegistry() {
		// No TenantDataSourceProvider -> no TenantDataSourceRegistry -> no initializer
		contextRunner.run(ctx ->
				assertThat(ctx).doesNotHaveBean(TenantSchemaInitializer.class));
	}

	@Test
	void autoConfig_registersSchemaInitializer_whenRegistryPresentAndFlywayOnClasspath() {
		contextRunner
				.withUserConfiguration(ProviderConfig.class)
				.run(ctx ->
						assertThat(ctx).hasSingleBean(TenantSchemaInitializer.class));
	}

	// -------------------------------------------------------------------------
	// TenantAwareDataSource (primary)
	// -------------------------------------------------------------------------

	@Test
	void autoConfig_doesNotCreateTenantAwareDataSource_withoutRegistry() {
		contextRunner.run(ctx ->
				assertThat(ctx).doesNotHaveBean(TenantAwareDataSource.class));
	}

	@Test
	void autoConfig_createsTenantAwareDataSourceAsPrimary_whenProviderPresent() {
		contextRunner
				.withUserConfiguration(ProviderConfig.class)
				.run(ctx -> {
					assertThat(ctx).hasSingleBean(TenantAwareDataSource.class);
					// Verify it is the primary DataSource
					assertThat(ctx.getBean(DataSource.class))
							.isInstanceOf(TenantAwareDataSource.class);
				});
	}

	@Test
	void tenantAwareDataSource_failsClosedByDefault_andPropertyOptsOut() {
		contextRunner
				.withUserConfiguration(ProviderConfig.class)
				.run(ctx -> assertThat(ctx.getBean(TenantAwareDataSource.class).isFailOnMissingContext()).isTrue());

		contextRunner
				.withUserConfiguration(ProviderConfig.class)
				.withPropertyValues("holon.tenant.data.fail-on-missing-context=false")
				.run(ctx -> assertThat(ctx.getBean(TenantAwareDataSource.class).isFailOnMissingContext()).isFalse());
	}

	@Test
	void tenantAwareDataSource_usesConfiguredStrategy() {
		contextRunner
				.withUserConfiguration(ProviderConfig.class)
				.withPropertyValues("holon.tenant.data.schema-strategy=SHARED")
				.run(ctx -> {
					TenantAwareDataSource ds = ctx.getBean(TenantAwareDataSource.class);
					assertThat(ds.getStrategy()).isEqualTo(TenantSchemaStrategy.SHARED);
				});
	}

	// -------------------------------------------------------------------------
	// Metrics (optional, only when a MeterRegistry bean is present)
	// -------------------------------------------------------------------------

	@Test
	void autoConfig_doesNotRegisterMetricsBinder_withoutMeterRegistry() {
		contextRunner
				.withUserConfiguration(ProviderConfig.class)
				.run(ctx -> assertThat(ctx)
						.doesNotHaveBean(TenantDataAutoConfiguration.TenantDataSourceMetricsBinder.class));
	}

	@Test
	void autoConfig_registersMetricsBinder_whenMeterRegistryPresent() {
		contextRunner
				.withUserConfiguration(ProviderConfig.class, MeterRegistryConfig.class)
				.run(ctx -> assertThat(ctx)
						.hasSingleBean(TenantDataAutoConfiguration.TenantDataSourceMetricsBinder.class));
	}

	@Test
	void autoConfig_registersPoolGauges_whenMeterRegistryPresent() {
		contextRunner
				.withUserConfiguration(ProviderConfig.class, MeterRegistryConfig.class)
				.withPropertyValues("holon.tenant.data.max-pools=42")
				.run(ctx -> {
					MeterRegistry meterRegistry = ctx.getBean(MeterRegistry.class);
					// Force the binder bean to actually be created (Spring beans are lazy by
					// default only under @Lazy; ApplicationContextRunner eagerly instantiates
					// all beans on refresh, so simply reading the gauges below is sufficient).
					assertThat(meterRegistry.find("holon.tenant.datasource.pools.max").gauge())
							.isNotNull();
					assertThat(meterRegistry.find("holon.tenant.datasource.pools.max").gauge().value())
							.isEqualTo(42d);
					assertThat(meterRegistry.find("holon.tenant.datasource.pools.active").gauge())
							.isNotNull();
					// 1, not 0: the framework's platform-schema migration runs at startup (Flyway is
					// on this test classpath) and takes the platform/bootstrap pool. size() counts it
					// by design — activeTenantIds() is the set of real tenants.
					assertThat(meterRegistry.find("holon.tenant.datasource.pools.active").gauge().value())
							.isEqualTo(1d);
				});
	}

	// -------------------------------------------------------------------------
	// Strategy selection: default provider vs. DATABASE_PER_TENANT fail-closed
	// -------------------------------------------------------------------------

	@Test
	void autoConfig_defaultStrategy_registersSchemaPerTenantProvider() {
		contextRunner
				.withUserConfiguration(DataSourcePropertiesConfig.class)
				.run(ctx -> {
					assertThat(ctx).hasNotFailed();
					assertThat(ctx).hasSingleBean(TenantDataSourceProvider.class);
					assertThat(ctx.getBean(TenantDataSourceProvider.class))
							.isInstanceOf(SchemaPerTenantDataSourceProvider.class);
					assertThat(ctx.getBean(TenantAwareDataSource.class).getStrategy())
							.isEqualTo(TenantSchemaStrategy.SCHEMA_PER_TENANT);
				});
	}

	@Test
	void autoConfig_databasePerTenantWithoutProvider_failsStartup_namingStrategy() {
		// No DataSourceProperties either: the guard must still fail closed rather than let
		// startup pass without any routing DataSource.
		contextRunner
				.withPropertyValues("holon.tenant.data.schema-strategy=DATABASE_PER_TENANT")
				.run(ctx -> {
					assertThat(ctx).hasFailed();
					assertThat(rootCause(ctx.getStartupFailure()))
							.isInstanceOf(IllegalStateException.class)
							.hasMessageContaining("DATABASE_PER_TENANT")
							.hasMessageContaining("TenantDataSourceProvider")
							.hasMessageContaining("SCHEMA_PER_TENANT");
				});
	}

	@Test
	void autoConfig_databasePerTenantWithoutProviderWithDataSourceProperties_failsStartup_namingStrategy() {
		// Realistic Spring Boot shape: spring.datasource.* is bound (DataSourceProperties
		// present), so the default schema-per-tenant provider would otherwise be built.
		contextRunner
				.withUserConfiguration(DataSourcePropertiesConfig.class)
				.withPropertyValues("holon.tenant.data.schema-strategy=DATABASE_PER_TENANT")
				.run(ctx -> {
					assertThat(ctx).hasFailed();
					assertThat(rootCause(ctx.getStartupFailure()))
							.isInstanceOf(IllegalStateException.class)
							.hasMessageContaining("DATABASE_PER_TENANT")
							.hasMessageContaining("TenantDataSourceProvider")
							.hasMessageContaining("SCHEMA_PER_TENANT");
				});
	}

	@Test
	void autoConfig_databasePerTenantWithApplicationProvider_startsAndRoutesByTenant() {
		contextRunner
				.withUserConfiguration(DatabasePerTenantProviderConfig.class)
				.withPropertyValues("holon.tenant.data.schema-strategy=DATABASE_PER_TENANT")
				.run(ctx -> {
					assertThat(ctx).hasNotFailed();
					assertThat(ctx).hasSingleBean(TenantDataSourceProvider.class);
					assertThat(ctx.getBean(TenantDataSourceProvider.class))
							.isInstanceOf(RecordingDatabasePerTenantProvider.class);

					TenantAwareDataSource router = ctx.getBean(TenantAwareDataSource.class);
					assertThat(router.getStrategy()).isEqualTo(TenantSchemaStrategy.DATABASE_PER_TENANT);
					assertThat(ctx.getBean(TenantSchemaInitializer.class).getStrategy())
							.isEqualTo(TenantSchemaStrategy.DATABASE_PER_TENANT);

					TenantContext.set(TenantDetails.builder("acme").build());
					try {
						openAndCloseConnection(router);
					} finally {
						TenantContext.clear();
					}

					// null comes first: the framework's platform-schema migration runs at startup and
					// asks the provider for the platform/bootstrap connection (tenantId == null),
					// before the tenant-bound call below.
					assertThat(((RecordingDatabasePerTenantProvider)
							ctx.getBean(TenantDataSourceProvider.class)).requestedTenantIds)
							.containsExactly(null, "acme");
				});
	}

	@Test
	void autoConfig_wiresMeterRegistryIntoSchemaPerTenantProvider() {
		// Uses the REAL default provider (built from DataSourceProperties), not the
		// test's simplified ProviderConfig, so the concrete SchemaPerTenantDataSourceProvider
		// type is actually exercised.
		new ApplicationContextRunner()
				.withConfiguration(AutoConfigurations.of(TenantDataAutoConfiguration.class))
				.withUserConfiguration(MeterRegistryConfig.class, DataSourcePropertiesConfig.class)
				.withPropertyValues("holon.tenant.data.dialect=H2")
				.run(ctx -> {
					TenantDataSourceProvider provider = ctx.getBean(TenantDataSourceProvider.class);
					assertThat(provider)
							.isInstanceOf(SchemaPerTenantDataSourceProvider.class);
					// Creating the bootstrap/platform pool (tenantId == null, no schema-switch
					// SQL applied — see class Javadoc) now publishes hikaricp.* metrics tagged
					// with this pool's name, proving the MeterRegistry was actually wired in
					// (not merely present in the context). A per-tenant pool would behave
					// identically but additionally requires the tenant schema to already exist.
					provider.getDataSource(null);
					MeterRegistry meterRegistry = ctx.getBean(MeterRegistry.class);
					assertThat(meterRegistry.find("hikaricp.connections.active")
							.tag("pool", "platform-master").gauge())
							.isNotNull();
				});
	}

	// -------------------------------------------------------------------------
	// PlatformSchemaInitializer (the framework's own platform-schema migrations)
	// -------------------------------------------------------------------------

	@Test
	void autoConfig_doesNotRegisterPlatformSchemaInitializer_withoutRegistry() {
		// No TenantDataSourceProvider -> no registry -> nothing to migrate against.
		contextRunner.run(ctx ->
				assertThat(ctx).doesNotHaveBean(PlatformSchemaInitializer.class));
	}

	@Test
	void autoConfig_registersPlatformSchemaInitializer_whenRegistryPresentAndFlywayOnClasspath() {
		contextRunner
				.withUserConfiguration(ProviderConfig.class)
				.run(ctx -> assertThat(ctx).hasSingleBean(PlatformSchemaInitializer.class));
	}

	@Test
	void autoConfig_platformMigration_createsTheFrameworkTablesOnThePlatformConnection() {
		contextRunner
				.withUserConfiguration(SharedPlatformDataSourceConfig.class)
				.run(ctx -> {
					assertThat(ctx).hasNotFailed();
					DataSource platform = SharedPlatformDataSourceConfig.PLATFORM;
					assertThat(tableExists(platform, "job_locks")).isTrue();
					assertThat(tableExists(platform, "tenant_job_run")).isTrue();
					// Its own history, so the framework's versions cannot collide with the
					// application's own Flyway history.
					assertThat(tableExists(platform, PlatformSchemaInitializer.DEFAULT_HISTORY_TABLE)).isTrue();
				});
	}

	@Test
	void autoConfig_platformMigrationDisabled_opensNoPoolAndCreatesNothing() {
		contextRunner
				.withUserConfiguration(DatabasePerTenantProviderConfig.class)
				.withPropertyValues("holon.tenant.data.platform-migration.enabled=false")
				.run(ctx -> {
					assertThat(ctx).hasNotFailed();
					// A switched-off migration must not open the platform pool as a side effect of
					// the bean existing: the provider is never asked for anything.
					assertThat(((RecordingDatabasePerTenantProvider)
							ctx.getBean(TenantDataSourceProvider.class)).requestedTenantIds).isEmpty();
					assertThat(ctx.getBean(TenantDataSourceRegistry.class).size()).isZero();
				});
	}

	@Test
	void autoConfig_platformMigrationWithNoUsableLocation_failsStartupExplainingTheSwitch() {
		contextRunner
				.withUserConfiguration(ProviderConfig.class)
				.withPropertyValues("holon.tenant.data.platform-migration.locations=")
				.run(ctx -> {
					assertThat(ctx).hasFailed();
					assertThat(rootCause(ctx.getStartupFailure()))
							.isInstanceOf(IllegalStateException.class)
							.hasMessageContaining("platform-migration.locations is empty")
							.hasMessageContaining("enabled=false");
				});
	}

	// -------------------------------------------------------------------------
	// SharedSchemaInitializer (the tenant-schema migrations, applied to the one shared schema)
	// -------------------------------------------------------------------------

	/** The stand-in location the tenant-data tests can see; the real scripts ship in tenant-onboarding. */
	private static final String SHARED_TEST_LOCATION = "classpath:db/shared-migration-test";

	@Test
	void autoConfig_doesNotRegisterSharedSchemaInitializer_withoutRegistry() {
		// No TenantDataSourceProvider -> no registry -> nothing to migrate against.
		contextRunner.withPropertyValues("holon.tenant.data.schema-strategy=SHARED")
				.run(ctx -> assertThat(ctx).doesNotHaveBean(SharedSchemaInitializer.class));
	}

	@Test
	void autoConfig_doesNotRegisterSharedSchemaInitializer_underThePerTenantStrategies() {
		// Default (SCHEMA_PER_TENANT) and DATABASE_PER_TENANT: each tenant owns its own schema or
		// database and TenantSchemaInitializer provisions it, so there is no shared schema to migrate.
		contextRunner.withUserConfiguration(ProviderConfig.class)
				.run(ctx -> assertThat(ctx).doesNotHaveBean(SharedSchemaInitializer.class));

		contextRunner.withUserConfiguration(DatabasePerTenantProviderConfig.class)
				.withPropertyValues("holon.tenant.data.schema-strategy=DATABASE_PER_TENANT")
				.run(ctx -> assertThat(ctx).doesNotHaveBean(SharedSchemaInitializer.class));
	}

	@Test
	void autoConfig_registersSharedSchemaInitializer_underSharedStrategy() {
		contextRunner.withUserConfiguration(ProviderConfig.class)
				.withPropertyValues("holon.tenant.data.schema-strategy=SHARED")
				.run(ctx -> assertThat(ctx).hasSingleBean(SharedSchemaInitializer.class));
	}

	@Test
	void autoConfig_sharedMigration_createsTheTenantTablesInTheSharedSchema() {
		contextRunner.withUserConfiguration(SharedPlatformDataSourceConfig.class)
				.withPropertyValues("holon.tenant.data.schema-strategy=SHARED",
						"holon.tenant.data.shared-migration.locations=" + SHARED_TEST_LOCATION)
				.run(ctx -> {
					assertThat(ctx).hasNotFailed();
					DataSource shared = SharedPlatformDataSourceConfig.PLATFORM;
					assertThat(tableExists(shared, "shared_test_table")).isTrue();
					// Its own history, so the shipped tenant versions never land in an application's own
					// Flyway history, where they would collide with its numbering.
					assertThat(tableExists(shared, SharedSchemaInitializer.DEFAULT_HISTORY_TABLE)).isTrue();
					assertThat(tableExists(shared, "flyway_schema_history")).isFalse();
				});
	}

	@Test
	void autoConfig_sharedMigrationDisabled_opensNoPoolAndCreatesNothing() {
		contextRunner.withUserConfiguration(DatabasePerTenantProviderConfig.class)
				.withPropertyValues("holon.tenant.data.schema-strategy=SHARED",
						// The platform run would open the platform pool on its own; switched off here so the
						// assertion below is about the shared run only.
						"holon.tenant.data.platform-migration.enabled=false",
						"holon.tenant.data.shared-migration.enabled=false")
				.run(ctx -> {
					assertThat(ctx).hasNotFailed();
					// A switched-off migration must not open the platform pool as a side effect of the
					// bean existing: the provider is never asked for anything.
					assertThat(((RecordingDatabasePerTenantProvider)
							ctx.getBean(TenantDataSourceProvider.class)).requestedTenantIds).isEmpty();
					assertThat(ctx.getBean(TenantDataSourceRegistry.class).size()).isZero();
				});
	}

	@Test
	void autoConfig_sharedMigrationWithNoUsableLocation_failsStartupExplainingTheSwitch() {
		contextRunner.withUserConfiguration(ProviderConfig.class)
				.withPropertyValues("holon.tenant.data.schema-strategy=SHARED",
						"holon.tenant.data.shared-migration.locations=")
				.run(ctx -> {
					assertThat(ctx).hasFailed();
					assertThat(rootCause(ctx.getStartupFailure()))
							.isInstanceOf(IllegalStateException.class)
							.hasMessageContaining("shared-schema migration has no usable location")
							.hasMessageContaining("enabled=false");
				});
	}

	// -------------------------------------------------------------------------
	// Support configurations
	// -------------------------------------------------------------------------

	@Configuration
	static class MeterRegistryConfig {
		@Bean
		MeterRegistry meterRegistry() {
			return new SimpleMeterRegistry();
		}
	}

	@Configuration
	static class DataSourcePropertiesConfig {
		@Bean
		org.springframework.boot.jdbc.autoconfigure.DataSourceProperties dataSourceProperties() {
			org.springframework.boot.jdbc.autoconfigure.DataSourceProperties properties =
					new org.springframework.boot.jdbc.autoconfigure.DataSourceProperties();
			properties.setUrl("jdbc:h2:mem:metricswiring;DB_CLOSE_DELAY=-1");
			properties.setDriverClassName("org.h2.Driver");
			return properties;
		}
	}

	@Configuration
	static class CustomResolverConfig {
		@Bean
		SchemaNameResolver schemaNameResolver() {
			return tenantId -> "fixed_schema";
		}
	}

	@Configuration
	static class DatabasePerTenantProviderConfig {
		@Bean
		TenantDataSourceProvider tenantDataSourceProvider() {
			return new RecordingDatabasePerTenantProvider();
		}
	}

	static class RecordingDatabasePerTenantProvider implements TenantDataSourceProvider {
		final List<String> requestedTenantIds = new ArrayList<>();

		@Override
		public DataSource getDataSource(String tenantId) {
			requestedTenantIds.add(tenantId);
			return new EmbeddedDatabaseBuilder()
					.setType(EmbeddedDatabaseType.H2)
					.setName("dbpt_" + tenantId + "_" + System.nanoTime())
					.build();
		}
	}

	/**
	 * Context runner consumers cannot propagate checked exceptions; opening the routed
	 * connection is wrapped so the test still fails loudly if the tenant connection breaks.
	 */
	private static void openAndCloseConnection(DataSource dataSource) {
		try (Connection connection = dataSource.getConnection()) {
			assertThat(connection).isNotNull();
		} catch (Exception e) {
			throw new IllegalStateException("Could not open a connection through the tenant router", e);
		}
	}

	private static Throwable rootCause(Throwable throwable) {
		Throwable current = throwable;
		while (current.getCause() != null && current.getCause() != current) {
			current = current.getCause();
		}
		return current;
	}

	@Configuration
	static class ProviderConfig {
		@Bean
		TenantDataSourceProvider tenantDataSourceProvider() {
			return id -> new EmbeddedDatabaseBuilder()
					.setType(EmbeddedDatabaseType.H2)
					.setName("tenant_" + id + "_" + System.nanoTime())
					.build();
		}
	}

	@Configuration
	static class CustomTenantTableRegistryConfig {
		@Bean
		TenantTableRegistry tenantTableRegistry() {
			return () -> List.of(
					TenantTableDescriptor.of("crm_account", "tenant_id", "test"));
		}
	}

	/**
	 * A provider that answers every tenant id — including {@code null}, the platform/bootstrap
	 * connection — with one and the same database, so a test can inspect what the platform-schema
	 * migration actually created.
	 */
	@Configuration
	static class SharedPlatformDataSourceConfig {

		static final DataSource PLATFORM = new EmbeddedDatabaseBuilder()
				.setType(EmbeddedDatabaseType.H2)
				.setName("platform_migration_" + System.nanoTime())
				.build();

		@Bean
		TenantDataSourceProvider tenantDataSourceProvider() {
			return id -> PLATFORM;
		}
	}

	/** Whether the given table exists in the PUBLIC schema of the given database. */
	private static boolean tableExists(DataSource dataSource, String table) {
		try (Connection connection = dataSource.getConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("SELECT count(*) FROM information_schema.tables "
						+ "WHERE table_schema = 'PUBLIC' AND upper(table_name) = '" + table.toUpperCase() + "'")) {
			rows.next();
			return rows.getInt(1) == 1;
		} catch (SQLException e) {
			throw new IllegalStateException("Could not inspect the platform schema for table " + table, e);
		}
	}
}

