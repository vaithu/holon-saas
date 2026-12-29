package com.holonplatform.multitenant.data.config;

import com.holonplatform.jdbc.TenantDataSourceProvider;
import com.holonplatform.multitenant.data.SchemaInitSqlProvider;
import com.holonplatform.multitenant.data.SchemaNameResolver;
import com.holonplatform.multitenant.data.TenantDataSourceRegistry;
import com.holonplatform.multitenant.data.TenantSchemaStrategy;
import com.holonplatform.multitenant.data.datasource.BoundedTenantDataSourceRegistry;
import com.holonplatform.multitenant.data.datasource.SchemaPerTenantDataSourceProvider;
import com.holonplatform.multitenant.data.datasource.TenantAwareDataSource;
import com.holonplatform.multitenant.data.lifecycle.SqlTenantTableDataAccess;
import com.holonplatform.multitenant.data.migration.PlatformSchemaInitializer;
import com.holonplatform.multitenant.data.migration.SharedSchemaInitializer;
import com.holonplatform.multitenant.data.migration.TenantSchemaInitializer;
import com.holonplatform.multitenant.lifecycle.FrameworkTenantTables;
import com.holonplatform.multitenant.lifecycle.TenantTableDataAccess;
import com.holonplatform.multitenant.lifecycle.TenantTableRegistry;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import org.flywaydb.core.Flyway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;

import java.util.Arrays;
import java.util.List;

/**
 * Spring Boot auto-configuration for the multi-tenant data layer.
 *
 * <h2>What is auto-configured</h2>
 * <ul>
 *   <li><strong>{@link SchemaNameResolver}</strong> — default prefix/suffix-based resolver</li>
 *   <li><strong>{@link SchemaInitSqlProvider}</strong> — dialect-specific SQL provider</li>
 *   <li><strong>{@link TenantDataSourceProvider}</strong> — the default
 *       {@link SchemaPerTenantDataSourceProvider}, built from {@code spring.datasource.*}
 *       properties (via {@code DataSourceProperties}), when {@code spring-boot-jdbc} is on the
 *       classpath. Skipped when the application declares its own bean of this type instead.</li>
 *   <li><strong>{@link TenantDataSourceRegistry}</strong> — bounded LRU pool registry
 *       (registered only when {@link TenantDataSourceProvider} bean is present)</li>
 *   <li><strong>{@link TenantAwareDataSource}</strong> — routing DataSource registered as
 *       {@code @Primary} (can be disabled via {@code holon.tenant.data.primary-data-source=false})</li>
 *   <li><strong>{@link TenantSchemaInitializer}</strong> — Flyway initializer (only when
 *       Flyway is on the classpath and {@link TenantDataSourceRegistry} exists)</li>
 *   <li><strong>{@link PlatformSchemaInitializer}</strong> — the framework's own platform-schema
 *       migrations ({@code job_locks}, {@code tenant_job_run}), applied to the platform connection
 *       in their own Flyway history. Same conditions as the tenant initializer; switched off with
 *       {@code holon.tenant.data.platform-migration.enabled=false}.</li>
 *   <li><strong>{@link SharedSchemaInitializer}</strong> — the framework's tenant-schema
 *       migrations applied to the one shared schema, registered <em>only</em> under
 *       {@link TenantSchemaStrategy#SHARED}, where every tenant's rows live and where the
 *       operator console reads them from in platform scope. Own Flyway history; switched off with
 *       {@code holon.tenant.data.shared-migration.enabled=false}.</li>
 * </ul>
 *
 * <h2>What each strategy actually gets</h2>
 * <ul>
 *   <li><strong>{@link TenantSchemaStrategy#SCHEMA_PER_TENANT}</strong> (default) — fully
 *       auto-configured: the default provider creates one HikariCP pool per tenant against the
 *       {@code spring.datasource.*} database and switches schema via {@code connectionInitSql}.</li>
 *   <li><strong>{@link TenantSchemaStrategy#SHARED}</strong> — the router always requests the
 *       platform/shared connection ({@code getDataSource(null)}), so one shared DataSource is
 *       used. The framework adds <strong>no</strong> {@code tenant_id} discriminator, query
 *       predicate, filter or interceptor: isolation is entirely the application's job. It does
 *       apply its tenant-schema migrations to that shared schema once at startup
 *       ({@link SharedSchemaInitializer}), because under {@code SHARED} those tables have to
 *       exist there — creating them adds no isolation whatsoever.</li>
 *   <li><strong>{@link TenantSchemaStrategy#DATABASE_PER_TENANT}</strong> — <strong>not</strong>
 *       covered by the default provider, which describes a single database and cannot express
 *       per-tenant database connections. The application must declare its own
 *       {@link TenantDataSourceProvider} bean returning per-tenant connection details; without
 *       one, startup fails closed with an error naming the strategy and the two ways out. With
 *       such a provider, routing, pool registry and Flyway orchestration work as usual on top
 *       of it.</li>
 * </ul>
 *
 * <h2>Application responsibilities</h2>
 * <p>For {@code SCHEMA_PER_TENANT}: nothing beyond regular {@code spring.datasource.*}
 * properties. For {@code SHARED}: enforcing tenant isolation in every query yourself. For
 * {@code DATABASE_PER_TENANT}: declaring a {@link TenantDataSourceProvider} bean and
 * provisioning/owning the tenant databases.
 */
@AutoConfiguration
// The metrics section below conditions on a MeterRegistry bean, which Boot's own
// auto-configuration contributes. @ConditionalOnBean is evaluated in auto-configuration order,
// so without this the condition is tested before the registry exists and the pool gauges are
// silently never registered — the metrics look absent rather than broken. Referenced by name
// because the packages moved between Boot 3 and Boot 4; unknown names are simply ignored.
@AutoConfigureAfter(name = {
		"org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration",
		"org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration",
		"org.springframework.boot.micrometer.metrics.autoconfigure.export.simple.SimpleMetricsExportAutoConfiguration",
		"org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration",
		"org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration",
		"org.springframework.boot.actuate.autoconfigure.metrics.export.simple.SimpleMetricsExportAutoConfiguration"
})
@EnableConfigurationProperties(TenantDataProperties.class)
public class TenantDataAutoConfiguration {

	private static final Logger log = LoggerFactory.getLogger(TenantDataAutoConfiguration.class);

	// -------------------------------------------------------------------------
	// SchemaNameResolver
	// -------------------------------------------------------------------------

	@Bean
	@ConditionalOnMissingBean(SchemaNameResolver.class)
	public SchemaNameResolver schemaNameResolver(TenantDataProperties properties) {
		return SchemaNameResolver.withPrefixAndSuffix(
				properties.getSchemaPrefix(), properties.getSchemaSuffix());
	}

	// -------------------------------------------------------------------------
	// SchemaInitSqlProvider
	// -------------------------------------------------------------------------

	@Bean
	@ConditionalOnMissingBean(SchemaInitSqlProvider.class)
	public SchemaInitSqlProvider schemaInitSqlProvider(TenantDataProperties properties) {
		return SchemaInitSqlProvider.forDialect(properties.getDialect());
	}

	// -------------------------------------------------------------------------
	// TenantDataSourceProvider — default, built from spring.datasource.* properties
	// -------------------------------------------------------------------------

	/**
	 * Builds a default {@link TenantDataSourceProvider} from Spring Boot's own
	 * {@link DataSourceProperties} (the plain POJO bound from {@code spring.datasource.*}) —
	 * deliberately <em>not</em> from a {@code DataSource}/{@code HikariDataSource}-typed bean.
	 * A {@code spring-boot-data-source-decorator} (or similar) library transitively present on
	 * an application's classpath wraps every {@code DataSource} bean in a proxy via a
	 * {@code BeanPostProcessor}, silently making any bean declared as concrete type
	 * {@code HikariDataSource} an incompatible type once injected elsewhere. Reading the
	 * connection details as plain strings and building the Hikari template inline — never
	 * registering it as its own bean — sidesteps that entirely. This is exactly the workaround
	 * a real consuming application had to discover independently before this default existed.
	 *
	 * <p>Only the single-database layout ({@code SCHEMA_PER_TENANT}, and the shared connection
	 * used by {@code SHARED}) can be built from {@code spring.datasource.*}. When the configured
	 * strategy is {@link TenantSchemaStrategy#DATABASE_PER_TENANT} and no application-supplied
	 * provider bean exists, this method throws instead of returning a schema-switching provider:
	 * a provider against one database would silently run schema-per-tenant while the operator
	 * believes tenants are isolated by database.
	 *
	 * <p>Skipped when the application already declares its own {@link TenantDataSourceProvider}
	 * bean, or when no {@link DataSourceProperties} bean is present (e.g.
	 * {@code spring-boot-jdbc} isn't on the classpath at all, or Spring Boot's own
	 * {@code DataSourceAutoConfiguration} hasn't run for some reason).
	 */
	@Bean
	@ConditionalOnBean(DataSourceProperties.class)
	@ConditionalOnMissingBean(TenantDataSourceProvider.class)
	public TenantDataSourceProvider tenantDataSourceProvider(
			DataSourceProperties dataSourceProperties,
			SchemaNameResolver schemaNameResolver,
			SchemaInitSqlProvider schemaInitSqlProvider,
			TenantDataProperties tenantDataProperties) {

		if (tenantDataProperties.getSchemaStrategy() == TenantSchemaStrategy.DATABASE_PER_TENANT) {
			throw databasePerTenantRequiresProvider();
		}

		// The registry reads a pool-max-size of zero or less as "no connection budget", which is
		// legitimate for a provider that sizes its own pools. This provider does not: it hands the
		// value to HikariCP as maximumPoolSize, which rejects anything below 1 — and it would do so
		// when the first tenant pool is created, in the middle of a request, with HikariCP's own
		// message rather than the property name.
		if (tenantDataProperties.getPoolMaxSize() < 1) {
			throw new IllegalStateException(
					"holon.tenant.data.pool-max-size is " + tenantDataProperties.getPoolMaxSize()
							+ ", but the default schema-per-tenant provider passes it to HikariCP as "
							+ "maximumPoolSize, which must be at least 1. Set holon.tenant.data.pool-max-size to "
							+ "the number of connections one tenant pool may open; to switch the connection "
							+ "budget off, set holon.tenant.data.max-total-connections=0 instead.");
		}

		HikariDataSource template = new HikariDataSource();
		template.setJdbcUrl(dataSourceProperties.determineUrl());
		template.setUsername(dataSourceProperties.getUsername());
		template.setPassword(dataSourceProperties.getPassword());
		template.setDriverClassName(dataSourceProperties.determineDriverClassName());

		return SchemaPerTenantDataSourceProvider.from(
				template, schemaNameResolver, schemaInitSqlProvider, tenantDataProperties);
	}

	// -------------------------------------------------------------------------
	// DATABASE_PER_TENANT fail-closed guard
	// -------------------------------------------------------------------------

	/**
	 * Marker bean returned by {@link #databasePerTenantProviderGuard(TenantDataProperties)} when
	 * the strategy is not {@code DATABASE_PER_TENANT}; carries no state. It exists only so the
	 * guard method has a return type that Spring can instantiate eagerly at startup.
	 */
	static final class DatabasePerTenantProviderGuard {
	}

	/**
	 * Fails startup when {@code DATABASE_PER_TENANT} is selected and the application declared
	 * no {@link TenantDataSourceProvider} bean of its own.
	 *
	 * <p>Mechanism: throwing from the bean method rather than gating with a {@code @Conditional}
	 * gives the clearest failure. A condition can only suppress bean registration — the context
	 * would still start (just without the routing DataSource, or with the wrong default one) and
	 * no explanation would be shown. An exception aborts context refresh and surfaces this exact
	 * message as the startup failure's root cause. The guard is a separate bean from
	 * {@link #tenantDataSourceProvider} because that method is conditional on
	 * {@link DataSourceProperties}: an application without Spring Boot's JDBC
	 * auto-configuration would otherwise skip it silently and never see the failure.
	 *
	 * <p>The condition skips this guard whenever the application supplied its own provider, and
	 * whenever {@code DataSourceProperties} is present (in that case the default provider method
	 * above performs the same fail-closed check).
	 */
	@Bean
	@ConditionalOnMissingBean({TenantDataSourceProvider.class, DataSourceProperties.class})
	public DatabasePerTenantProviderGuard databasePerTenantProviderGuard(TenantDataProperties properties) {
		if (properties.getSchemaStrategy() == TenantSchemaStrategy.DATABASE_PER_TENANT) {
			throw databasePerTenantRequiresProvider();
		}
		return new DatabasePerTenantProviderGuard();
	}

	/**
	 * Single failure for every {@code DATABASE_PER_TENANT}-without-provider path, so operators
	 * always see the same explanation and remedies.
	 */
	private static IllegalStateException databasePerTenantRequiresProvider() {
		return new IllegalStateException(
				"holon.tenant.data.schema-strategy=DATABASE_PER_TENANT requires an application-supplied "
				+ "com.holonplatform.jdbc.TenantDataSourceProvider bean returning per-tenant JDBC "
				+ "connection details (one database per tenant). The default provider built from "
				+ "spring.datasource.* connects every tenant to the same database and only switches "
				+ "schemas, which is SCHEMA_PER_TENANT. Declare a TenantDataSourceProvider bean, or set "
				+ "holon.tenant.data.schema-strategy=SCHEMA_PER_TENANT.");
	}

	// -------------------------------------------------------------------------
	// TenantDataSourceRegistry  (only when a TenantDataSourceProvider bean exists)
	// -------------------------------------------------------------------------

	@Bean
	@ConditionalOnBean(TenantDataSourceProvider.class)
	@ConditionalOnMissingBean(TenantDataSourceRegistry.class)
	public TenantDataSourceRegistry tenantDataSourceRegistry(TenantDataSourceProvider provider,
			TenantDataProperties properties) {
		if (properties.getMaxTotalConnections() > 0
				&& !(provider instanceof SchemaPerTenantDataSourceProvider)) {
			log.warn("The global connection budget is enforced using holon.tenant.data.pool-max-size ({}) "
					+ "as the maximum connections per tenant, but the TenantDataSourceProvider in use ({}) is "
					+ "not this framework's own and does not size its pools from that property. Set "
					+ "pool-max-size to what that provider actually opens per tenant, or set "
					+ "max-total-connections=0 to disable the budget.",
					properties.getPoolMaxSize(), provider.getClass().getName());
		}
		return new BoundedTenantDataSourceRegistry(provider, properties.getMaxPools(),
				properties.getPoolMaxSize(), properties.getMaxTotalConnections());
	}

	// -------------------------------------------------------------------------
	// TenantTableDataAccess — row-level erasure/export over tenant-schema tables
	// -------------------------------------------------------------------------

	/**
	 * Registers the {@link TenantTableDataAccess} bean used by tenant offboarding to export
	 * and erase a tenant's rows in its tenant-schema tables.
	 *
	 * <p>Descriptors come from every {@link TenantTableRegistry} bean. When the application
	 * declares no registry bean, {@link FrameworkTenantTables#registry()} supplies the framework's
	 * own tables; an application that declares its own registries controls the full list (and can
	 * include {@link FrameworkTenantTables#registry()} to extend rather than replace the
	 * framework's tables). {@code @ConditionalOnBean(TenantDataSourceRegistry.class)} is checked
	 * here (method declaration order matters: the registry bean above is already registered when
	 * this condition is evaluated).
	 */
	@Bean
	@ConditionalOnBean(TenantDataSourceRegistry.class)
	@ConditionalOnMissingBean(TenantTableDataAccess.class)
	public TenantTableDataAccess tenantTableDataAccess(
			TenantDataSourceRegistry registry,
			TenantDataProperties properties,
			ObjectProvider<TenantTableRegistry> registries) {
		List<TenantTableRegistry> tableRegistries = registries.orderedStream().toList();
		if (tableRegistries.isEmpty()) {
			tableRegistries = List.of(FrameworkTenantTables.registry());
		}
		return new SqlTenantTableDataAccess(registry, properties.getSchemaStrategy(), tableRegistries);
	}

	// -------------------------------------------------------------------------
	// TenantAwareDataSource  — primary DataSource
	// -------------------------------------------------------------------------

	/**
	 * Registers the {@link TenantAwareDataSource} as the {@code @Primary} DataSource
	 * for all strategies.
	 *
	 * <p>Skipped when {@code holon.tenant.data.primary-data-source=false} or when
	 * no {@link TenantDataSourceRegistry} is available (i.e. no
	 * {@code com.holonplatform.jdbc.TenantDataSourceProvider} bean is registered).
	 */
	@Bean("tenantAwareDataSource")
	@Primary
	@ConditionalOnBean(TenantDataSourceRegistry.class)
	@ConditionalOnMissingBean(name = "tenantAwareDataSource")
	@ConditionalOnProperty(name = "holon.tenant.data.primary-data-source", havingValue = "true", matchIfMissing = true)
	public TenantAwareDataSource tenantAwareDataSource(
			TenantDataSourceRegistry registry,
			TenantDataProperties properties) {
		TenantAwareDataSource dataSource = new TenantAwareDataSource(properties.getSchemaStrategy(), registry);
		dataSource.setFailOnMissingContext(properties.isFailOnMissingContext());
		// Infrastructure bootstrap (Hibernate dialect detection, platform Flyway migrations) needs
		// the platform connection before any tenant or platform scope exists. The window closes in
		// TenantAwareDataSource.afterSingletonsInstantiated(), i.e. before the context is refreshed,
		// so every request and background thread of the running application still fails closed.
		dataSource.setStartupPhase(true);
		return dataSource;
	}


	// -------------------------------------------------------------------------
	// TenantSchemaInitializer  — only when Flyway is on the classpath
	// -------------------------------------------------------------------------

	@Bean
	@ConditionalOnClass(Flyway.class)
	@ConditionalOnBean(TenantDataSourceRegistry.class)
	@ConditionalOnMissingBean(TenantSchemaInitializer.class)
	public TenantSchemaInitializer tenantSchemaInitializer(
			TenantDataSourceRegistry registry,
			SchemaNameResolver schemaNameResolver,
			TenantDataProperties properties,
			ApplicationEventPublisher eventPublisher) {

		TenantSchemaInitializer initializer = new TenantSchemaInitializer(
				registry, schemaNameResolver);
		initializer.setMigrationLocations(properties.getMigrationLocations());
		initializer.setEventPublisher(eventPublisher);
		initializer.setDialect(properties.getDialect());
		initializer.setAutoCreateSchema(properties.isAutoCreateSchema());
		initializer.setStrategy(properties.getSchemaStrategy());
		return initializer;
	}

	// -------------------------------------------------------------------------
	// PlatformSchemaInitializer  — the framework's own platform-schema migrations
	// -------------------------------------------------------------------------

	/**
	 * Applies the framework's own <em>platform-schema</em> migrations at startup: the two tables the
	 * framework addresses in platform scope ({@code job_locks}, {@code tenant_job_run}), which no
	 * tenant schema can hold.
	 *
	 * <p>Before this bean, every application had to write that DDL by hand and a framework upgrade
	 * that changed one of the tables became a per-application migration project. The scripts now
	 * ship on {@code classpath:db/platform-migration} and keep their <em>own</em> Flyway history
	 * table, so their versions can never collide with the tenant-schema history ({@code V1__},
	 * {@code V1.1__} ...) or with an application's own numbering — including under {@code SHARED},
	 * where the tenant scripts and the platform scripts run against the same database.
	 *
	 * <p>The platform connection comes from the registry ({@code getDataSource(null)}) rather than
	 * from a {@code DataSource} bean: it is the same pool the framework's job lock and job-run
	 * recorder use in platform scope, and it does not depend on which DataSource the application
	 * made primary (or on {@code holon.tenant.data.primary-data-source}).
	 *
	 * <p>Registered only when Flyway is on the classpath and a {@link TenantDataSourceRegistry}
	 * exists — the same conditions as {@link TenantSchemaInitializer}. An application that
	 * provisions the platform schema itself turns this off with
	 * {@code holon.tenant.data.platform-migration.enabled=false} and then owns both tables.
	 */
	@Bean
	@ConditionalOnClass(Flyway.class)
	@ConditionalOnBean(TenantDataSourceRegistry.class)
	@ConditionalOnMissingBean(PlatformSchemaInitializer.class)
	public PlatformSchemaInitializer platformSchemaInitializer(
			TenantDataSourceRegistry registry,
			TenantDataProperties properties,
			Environment environment) {

		TenantDataProperties.PlatformMigration platform = properties.getPlatformMigration();
		warnWhenApplicationFlywayAlsoLists(environment, "db/platform-migration",
				"PlatformSchemaInitializer, history table '" + PlatformSchemaInitializer.DEFAULT_HISTORY_TABLE
						+ "'");

		// Resolved when the initializer migrates, not here: with the migration switched off this
		// bean must not open the platform pool as a side effect of being created.
		PlatformSchemaInitializer initializer = new PlatformSchemaInitializer(() -> registry.getDataSource(null));

		// Blank entries carry no location; dropping them keeps the failure below about "no location
		// configured" instead of a Flyway message about an unresolvable empty classpath entry.
		String[] configured = platform.getLocations();
		String[] locations = configured == null ? new String[0]
				: Arrays.stream(configured).filter(location -> location != null && !location.isBlank())
						.toArray(String[]::new);
		if (locations.length != (configured == null ? 0 : configured.length)) {
			log.warn("Ignoring {} blank entry/entries in holon.tenant.data.platform-migration.locations",
					Integer.valueOf((configured == null ? 0 : configured.length) - locations.length));
		}
		if (locations.length > 0) {
			initializer.setMigrationLocations(locations);
		} else if (platform.isEnabled()) {
			// Fail closed with the reason, rather than start with the framework's platform tables
			// missing and let the first scheduled job discover it at run time.
			throw new IllegalStateException(
					"holon.tenant.data.platform-migration.locations is empty, so the framework has nowhere "
							+ "to read its platform-schema migrations from. Restore the default "
							+ "(classpath:db/platform-migration), or set "
							+ "holon.tenant.data.platform-migration.enabled=false when the application creates "
							+ "the platform tables (job_locks, tenant_job_run) itself.");
		}

		initializer.setHistoryTable(platform.getHistoryTable());
		initializer.setBaselineOnMigrate(platform.isBaselineOnMigrate());
		initializer.setBaselineVersion(platform.getBaselineVersion());
		initializer.setEnabled(platform.isEnabled());
		return initializer;
	}

	/**
	 * Warns when the application's own Flyway configuration also lists the framework's platform
	 * location. Both runs then apply the same scripts — into two different history tables, which
	 * works but leaves the application's history claiming a migration it does not own, and puts the
	 * framework's {@code V1__} next to the application's own platform scripts, which is exactly the
	 * collision the separate history table exists to prevent.
	 *
	 * <p>Read from the {@link Environment} instead of a {@code Flyway} bean on purpose: resolving that
	 * bean here would force its creation while this auto-configuration is still being processed.
	 * A warning, not a failure — an application that already does this keeps working.
	 */
	private static void warnWhenApplicationFlywayAlsoLists(Environment environment, String location,
			String appliedBy) {
		String locations = environment.getProperty("spring.flyway.locations");
		if (locations == null || !locations.contains(location)) {
			return;
		}
		log.warn("spring.flyway.locations contains {}, but the framework applies those scripts itself ({}). "
				+ "The application's own Flyway run applies them a second time into its own history, where "
				+ "their versions can collide with the application's own scripts. Remove that location from "
				+ "spring.flyway.locations.", location, appliedBy);
	}

	// -------------------------------------------------------------------------
	// SharedSchemaInitializer — the tenant-schema migrations, applied to the one shared schema
	// -------------------------------------------------------------------------

	/**
	 * Applies the framework's tenant-schema migrations to the shared schema under
	 * {@link TenantSchemaStrategy#SHARED}, where every tenant's rows live and where the operator
	 * console reads them from in platform scope.
	 *
	 * <p>Registered only for {@code SHARED}: under the other two strategies each tenant owns its own
	 * schema or database and {@link TenantSchemaInitializer} provisions it. An application that keeps
	 * the framework's tenant tables somewhere else switches this off with
	 * {@code holon.tenant.data.shared-migration.enabled=false}.
	 *
	 * <p>Creating these tables adds no isolation: the framework still injects no {@code tenant_id}
	 * predicate under {@code SHARED}, so every query an application writes must scope itself to the
	 * current tenant.
	 */
	@Bean
	@ConditionalOnClass(Flyway.class)
	@ConditionalOnBean(TenantDataSourceRegistry.class)
	@ConditionalOnMissingBean(SharedSchemaInitializer.class)
	@ConditionalOnProperty(name = "holon.tenant.data.schema-strategy", havingValue = "SHARED")
	public SharedSchemaInitializer sharedSchemaInitializer(
			TenantDataSourceRegistry registry,
			TenantDataProperties properties,
			Environment environment) {

		TenantDataProperties.SharedMigration shared = properties.getSharedMigration();
		warnWhenApplicationFlywayAlsoLists(environment, "db/tenant-migration",
				"SharedSchemaInitializer under the SHARED strategy, history table '"
						+ SharedSchemaInitializer.DEFAULT_HISTORY_TABLE + "'");

		// Resolved when the initializer migrates, not here: with the migration switched off this
		// bean must not open the platform pool as a side effect of being created.
		SharedSchemaInitializer initializer = new SharedSchemaInitializer(() -> registry.getDataSource(null));

		// An unset location means "the same scripts the per-tenant run uses", so a deployment that
		// relocated them gets them here too.
		String[] configured = shared.getLocations() != null ? shared.getLocations()
				: properties.getMigrationLocations();
		String[] locations = configured == null ? new String[0]
				: Arrays.stream(configured).filter(location -> location != null && !location.isBlank())
						.toArray(String[]::new);
		if (locations.length != (configured == null ? 0 : configured.length)) {
			log.warn("Ignoring {} blank entry/entries in the shared-schema migration locations",
					Integer.valueOf((configured == null ? 0 : configured.length) - locations.length));
		}
		if (locations.length > 0) {
			initializer.setMigrationLocations(locations);
		} else if (shared.isEnabled()) {
			// Fail closed with the reason, rather than start with the framework's tenant tables missing
			// from the shared schema and let the first audit or invoice read discover it.
			throw new IllegalStateException(
					"The shared-schema migration has no usable location (holon.tenant.data.shared-migration.locations "
							+ "and holon.tenant.data.migration-locations are both empty), so the framework's tenant "
							+ "tables cannot be created in the shared schema. Restore classpath:db/tenant-migration, or "
							+ "set holon.tenant.data.shared-migration.enabled=false when the application owns those tables.");
		}

		initializer.setHistoryTable(shared.getHistoryTable());
		initializer.setBaselineOnMigrate(shared.isBaselineOnMigrate());
		initializer.setBaselineVersion(shared.getBaselineVersion());
		initializer.setEnabled(shared.isEnabled());
		return initializer;
	}

	// -------------------------------------------------------------------------
	// Metrics (optional) — isolated in its own nested @Configuration class, gated by
	// @ConditionalOnClass at the CLASS level, so that io.micrometer.core.instrument.MeterRegistry
	// is never resolved/loaded (and TenantDataAutoConfiguration itself never fails to load) when
	// Micrometer isn't on the application's classpath. Activates automatically as soon as a
	// MeterRegistry bean exists (e.g. via spring-boot-starter-actuator).
	// -------------------------------------------------------------------------

	@Configuration(proxyBeanMethods = false)
	@ConditionalOnClass(MeterRegistry.class)
	static class TenantDataMetricsConfiguration {

		/**
		 * Wires the {@link SchemaPerTenantDataSourceProvider} (when that's the active
		 * {@link TenantDataSourceProvider}) with the application's {@code MeterRegistry} so every
		 * per-tenant HikariCP pool self-reports {@code hikaricp.*} metrics, and registers gauges
		 * tracking how close the cached-pool count is to its configured bound — see
		 * {@link SchemaPerTenantDataSourceProvider}'s and {@link BoundedTenantDataSourceRegistry}'s
		 * class Javadoc for why both matter at 10k-user scale.
		 */
		@Bean
		@ConditionalOnBean(MeterRegistry.class)
		public TenantDataSourceMetricsBinder tenantDataSourceMetricsBinder(
				TenantDataSourceProvider provider,
				ObjectProvider<TenantDataSourceRegistry> registry,
				TenantDataProperties properties,
				MeterRegistry meterRegistry) {

			if (provider instanceof SchemaPerTenantDataSourceProvider schemaPerTenantProvider) {
				schemaPerTenantProvider.setMeterRegistry(meterRegistry);
			}
			registry.ifAvailable(r -> {
				meterRegistry.gauge("holon.tenant.datasource.pools.active", r, TenantDataSourceRegistry::size);
				meterRegistry.gauge("holon.tenant.datasource.pools.max", properties.getMaxPools());
				if (r instanceof BoundedTenantDataSourceRegistry bounded) {
					// Open pools include evicted pools that are still closing; the cache size alone
					// understates what the database sees, which is exactly what the budget caps.
					meterRegistry.gauge("holon.tenant.datasource.pools.open", bounded,
							reg -> reg.status().openPools());
					meterRegistry.gauge("holon.tenant.datasource.budget.rejections", bounded,
							reg -> reg.status().budgetRejections());
				}
			});
			return new TenantDataSourceMetricsBinder();
		}
	}

	/** No-op marker bean confirming {@link TenantDataMetricsConfiguration} ran; carries no state. */
	static final class TenantDataSourceMetricsBinder {
	}
}





