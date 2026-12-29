package com.holonplatform.multitenant.data.config;

import com.holonplatform.multitenant.config.ConfigurationChecks;
import com.holonplatform.multitenant.data.DatabaseDialect;
import com.holonplatform.multitenant.data.TenantSchemaStrategy;
import com.holonplatform.multitenant.data.migration.PlatformSchemaInitializer;
import com.holonplatform.multitenant.data.migration.SharedSchemaInitializer;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Arrays;

/**
 * Configuration properties for the multi-tenant data layer.
 *
 * <p>All properties are prefixed with {@code holon.tenant.data} in
 * {@code application.yml} / {@code application.properties}.
 *
 * <h2>Minimal YAML (schema-per-tenant on PostgreSQL)</h2>
 * <pre>{@code
 * holon:
 *   tenant:
 *     data:
 *       schema-strategy: SCHEMA_PER_TENANT
 *       dialect: POSTGRESQL
 *       schema-prefix: tenant_
 *       max-pools: 200
 *       pool-max-size: 5
 * }</pre>
 *
 * <h2>Shared-schema (simplest)</h2>
 * <pre>{@code
 * holon:
 *   tenant:
 *     data:
 *       schema-strategy: SHARED
 * }</pre>
 */
@ConfigurationProperties(prefix = "holon.tenant.data")
public class TenantDataProperties implements InitializingBean {

	/**
	 * Data isolation strategy. Default: {@link TenantSchemaStrategy#SCHEMA_PER_TENANT}.
	 * {@link TenantSchemaStrategy#DATABASE_PER_TENANT} requires an application-supplied
	 * {@link com.holonplatform.jdbc.TenantDataSourceProvider} bean — startup fails without one.
	 */
	private TenantSchemaStrategy schemaStrategy = TenantSchemaStrategy.SCHEMA_PER_TENANT;

	/** SQL dialect for the schema-switching connection init SQL. Default: POSTGRESQL. */
	private DatabaseDialect dialect = DatabaseDialect.POSTGRESQL;

	/** Schema name prefix applied by the default {@link com.holonplatform.multitenant.data.SchemaNameResolver}. Default: {@code "tenant_"}. */
	private String schemaPrefix = "tenant_";

	/** Schema name suffix. Default: empty string. */
	private String schemaSuffix = "";

	/** Maximum number of simultaneously cached per-tenant HikariCP pools. Default: 200. */
	private int maxPools = 200;

	/** Maximum connections per tenant HikariCP pool. Default: 5. */
	private int poolMaxSize = 5;

	/** Idle timeout (ms) for per-tenant pool connections. Default: 300 000 ms (5 min). */
	private long poolIdleTimeoutMs = 300_000L;

	/** Max lifetime (ms) for per-tenant pool connections. Default: 1 800 000 ms (30 min). */
	private long poolMaxLifetimeMs = 1_800_000L;

	/**
	 * Flyway migration SQL locations for tenant schemas (or, under
	 * {@code DATABASE_PER_TENANT}, each tenant database's default schema).
	 * Default: {@code classpath:db/tenant-migration}.
	 */
	private String[] migrationLocations = {"classpath:db/tenant-migration"};

	/** Whether to auto-register the tenant DataSource as the primary {@code DataSource} bean. Default: true. */
	private boolean primaryDataSource = true;

	/**
	 * Whether to create the tenant schema automatically before migration (requires CREATE SCHEMA
	 * privilege on the platform database). Default: true. Applies to
	 * {@link TenantSchemaStrategy#SCHEMA_PER_TENANT} only: under
	 * {@link TenantSchemaStrategy#DATABASE_PER_TENANT} the tenant database (and its default
	 * schema) is provisioned by the application and this flag is ignored.
	 */
	private boolean autoCreateSchema = true;

	/**
	 * Whether a connection request with no tenant bound and no platform-scope marker fails with
	 * {@link com.holonplatform.multitenant.exception.TenantContextException} instead of falling
	 * back to the platform/bootstrap pool. Default: {@code true} (fail closed).
	 *
	 * <p>Set to {@code false} only to restore the legacy fallback behaviour for an application
	 * that deliberately relies on it — a lost tenant context then silently reads and writes the
	 * platform schema.
	 */
	private boolean failOnMissingContext = true;

	/**
	 * Soft budget for the maximum number of database connections the per-tenant pool registry
	 * may open ({@code maxPools × poolMaxSize}). At startup, a WARN is logged when the configured
	 * values exceed this budget so the deployment does not exhaust the database's
	 * {@code max_connections}. Default: {@code 1000}; use {@code 0} or a negative value to
	 * disable the check.
	 */
	private long maxTotalConnections = 1000L;

	/**
	 * The framework's own <em>platform-schema</em> migrations: the tables the framework addresses in
	 * platform scope ({@code job_locks}, {@code tenant_job_run}), applied at startup by
	 * {@link PlatformSchemaInitializer}. They keep their own Flyway history table, so an application
	 * must <em>not</em> add {@code classpath:db/platform-migration} to its own Flyway locations.
	 */
	private final PlatformMigration platformMigration = new PlatformMigration();

	/**
	 * The framework's tenant-schema migrations applied to the one shared schema, for deployments
	 * that run under {@link TenantSchemaStrategy#SHARED}. There the tenant tables must exist in the
	 * platform schema - that is where every tenant's rows live, and where the operator console reads
	 * them from - so the framework creates them itself at startup.
	 *
	 * <p>Bound from {@code holon.tenant.data.shared-migration.*}. Only used when the strategy is
	 * {@code SHARED}; under the other two strategies each tenant owns its own schema or database and
	 * {@link com.holonplatform.multitenant.data.migration.TenantSchemaInitializer} provisions it.
	 */
	private final SharedMigration sharedMigration = new SharedMigration();

	/**
	 * Settings for the framework's own platform-schema migrations.
	 *
	 * <p>Bound from {@code holon.tenant.data.platform-migration.*}. The defaults are what a
	 * deployment wants: the framework creates the two tables it owns, in its own history, on every
	 * start. An application that provisions the platform schema itself (a DBA-owned DDL pipeline, a
	 * read-only application user) switches the whole thing off with {@code enabled=false} and then
	 * owns the two tables — {@code FrameworkPlatformTableNames} in {@code tenant-core} is the exact
	 * list.
	 */
	public static class PlatformMigration {

		/** Whether the framework applies its platform-schema migrations at startup. Default: {@code true}. */
		private boolean enabled = true;

		/**
		 * Locations the platform migrations are read from. Default:
		 * {@code classpath:db/platform-migration}. Override only to relocate the shipped scripts.
		 */
		private String[] locations = { PlatformSchemaInitializer.DEFAULT_LOCATION };

		/**
		 * Flyway history table the platform migrations keep, so their versions cannot collide with
		 * the tenant-schema history or an application's own numbering. Default:
		 * {@code tenant_platform_schema_history}.
		 */
		private String historyTable = PlatformSchemaInitializer.DEFAULT_HISTORY_TABLE;

		/**
		 * Whether an already-populated platform schema is baselined instead of failing. Default:
		 * {@code true}, so a deployment whose platform schema predates these scripts still receives
		 * them (the scripts are idempotent).
		 */
		private boolean baselineOnMigrate = true;

		/** Version an existing platform schema is baselined at. Default: {@code "0"}. */
		private String baselineVersion = "0";

		public boolean isEnabled() { return enabled; }
		public void setEnabled(boolean enabled) { this.enabled = enabled; }

		public String[] getLocations() { return locations; }
		public void setLocations(String[] locations) { this.locations = locations; }

		public String getHistoryTable() { return historyTable; }
		public void setHistoryTable(String historyTable) { this.historyTable = historyTable; }

		public boolean isBaselineOnMigrate() { return baselineOnMigrate; }
		public void setBaselineOnMigrate(boolean baselineOnMigrate) { this.baselineOnMigrate = baselineOnMigrate; }

		public String getBaselineVersion() { return baselineVersion; }
		public void setBaselineVersion(String baselineVersion) { this.baselineVersion = baselineVersion; }
	}

	/**
	 * Settings for the framework's tenant-schema migrations applied to the shared schema.
	 *
	 * <p>An application that keeps the framework's tenant tables somewhere else - its own Flyway
	 * schema, a database the platform connection does not reach - switches this off with
	 * {@code enabled=false} and owns those tables itself. Creating them adds no isolation: under
	 * {@code SHARED} every query the application writes must still scope itself to the current
	 * tenant.
	 */
	public static class SharedMigration {

		/** Whether the framework applies its tenant-schema migrations to the shared schema. Default: {@code true}. */
		private boolean enabled = true;

		/**
		 * Locations the shared-schema run reads. {@code null} (the default) means
		 * {@code holon.tenant.data.migration-locations}, so a deployment that relocated the tenant
		 * scripts gets the same scripts here.
		 */
		private String[] locations;

		/**
		 * Flyway history table the shared-schema run keeps, so the shipped versions never land in an
		 * application's own history. Default: {@code tenant_shared_schema_history}.
		 */
		private String historyTable = SharedSchemaInitializer.DEFAULT_HISTORY_TABLE;

		/**
		 * Whether a shared schema that already holds the framework's tables is baselined instead of
		 * failing. Default: {@code true}.
		 */
		private boolean baselineOnMigrate = true;

		/** Version an existing shared schema is baselined at. Default: {@code "0"}. */
		private String baselineVersion = "0";

		public boolean isEnabled() { return enabled; }
		public void setEnabled(boolean enabled) { this.enabled = enabled; }

		public String[] getLocations() { return locations; }
		public void setLocations(String[] locations) { this.locations = locations; }

		public String getHistoryTable() { return historyTable; }
		public void setHistoryTable(String historyTable) { this.historyTable = historyTable; }

		public boolean isBaselineOnMigrate() { return baselineOnMigrate; }
		public void setBaselineOnMigrate(boolean baselineOnMigrate) { this.baselineOnMigrate = baselineOnMigrate; }

		public String getBaselineVersion() { return baselineVersion; }
		public void setBaselineVersion(String baselineVersion) { this.baselineVersion = baselineVersion; }
	}

	// -------------------------------------------------------------------------
	// Getters / setters
	// -------------------------------------------------------------------------

	public TenantSchemaStrategy getSchemaStrategy() { return schemaStrategy; }
	public void setSchemaStrategy(TenantSchemaStrategy schemaStrategy) { this.schemaStrategy = schemaStrategy; }

	public DatabaseDialect getDialect() { return dialect; }
	public void setDialect(DatabaseDialect dialect) { this.dialect = dialect; }

	public String getSchemaPrefix() { return schemaPrefix; }
	public void setSchemaPrefix(String schemaPrefix) { this.schemaPrefix = schemaPrefix; }

	public String getSchemaSuffix() { return schemaSuffix; }
	public void setSchemaSuffix(String schemaSuffix) { this.schemaSuffix = schemaSuffix; }

	public int getMaxPools() { return maxPools; }
	public void setMaxPools(int maxPools) { this.maxPools = maxPools; }

	public int getPoolMaxSize() { return poolMaxSize; }
	public void setPoolMaxSize(int poolMaxSize) { this.poolMaxSize = poolMaxSize; }

	public long getPoolIdleTimeoutMs() { return poolIdleTimeoutMs; }
	public void setPoolIdleTimeoutMs(long poolIdleTimeoutMs) { this.poolIdleTimeoutMs = poolIdleTimeoutMs; }

	public long getPoolMaxLifetimeMs() { return poolMaxLifetimeMs; }
	public void setPoolMaxLifetimeMs(long poolMaxLifetimeMs) { this.poolMaxLifetimeMs = poolMaxLifetimeMs; }

	public String[] getMigrationLocations() { return migrationLocations; }
	public void setMigrationLocations(String[] migrationLocations) { this.migrationLocations = migrationLocations; }

	public boolean isPrimaryDataSource() { return primaryDataSource; }
	public void setPrimaryDataSource(boolean primaryDataSource) { this.primaryDataSource = primaryDataSource; }

	public boolean isAutoCreateSchema() { return autoCreateSchema; }
	public void setAutoCreateSchema(boolean autoCreateSchema) { this.autoCreateSchema = autoCreateSchema; }

	public boolean isFailOnMissingContext() { return failOnMissingContext; }
	public void setFailOnMissingContext(boolean failOnMissingContext) { this.failOnMissingContext = failOnMissingContext; }

	public long getMaxTotalConnections() { return maxTotalConnections; }
	public void setMaxTotalConnections(long maxTotalConnections) { this.maxTotalConnections = maxTotalConnections; }

	public PlatformMigration getPlatformMigration() { return platformMigration; }

	public SharedMigration getSharedMigration() { return sharedMigration; }

	/**
	 * Fails startup when a bound value cannot work.
	 *
	 * <p>{@code pool-max-size} is deliberately left out: a value of zero or less disables the
	 * global connection budget, which the registry documents, so it is only wrong where the default
	 * provider turns it into HikariCP's {@code maximumPoolSize} — and that path fails with its own
	 * message in {@link TenantDataAutoConfiguration}.
	 *
	 * <p>The two pool timeouts are checked for "not negative" rather than "positive" because zero
	 * is meaningful to HikariCP: no idle timeout, and no maximum lifetime.
	 *
	 * <p>The shared-migration names are checked only under {@code SHARED} with the run switched on:
	 * under any other strategy, or with {@code enabled=false}, nothing reads them, so a deployment is
	 * never failed over a value it does not use.
	 */
	public void validate() {
		ConfigurationChecks.requireNotNull(schemaStrategy, "holon.tenant.data.schema-strategy");
		ConfigurationChecks.requireNotNull(dialect, "holon.tenant.data.dialect");
		ConfigurationChecks.requirePositive(maxPools, "holon.tenant.data.max-pools");
		ConfigurationChecks.requireNotNegative(poolIdleTimeoutMs, "holon.tenant.data.pool-idle-timeout-ms");
		ConfigurationChecks.requireNotNegative(poolMaxLifetimeMs, "holon.tenant.data.pool-max-lifetime-ms");
		ConfigurationChecks.require(migrationLocations != null && migrationLocations.length > 0,
				"holon.tenant.data.migration-locations", "must name at least one location",
				migrationLocations == null ? null : Arrays.toString(migrationLocations));
		ConfigurationChecks.requireNoBlankEntries(Arrays.asList(migrationLocations),
				"holon.tenant.data.migration-locations");
		ConfigurationChecks.requireNotBlank(platformMigration.getHistoryTable(),
				"holon.tenant.data.platform-migration.history-table");
		ConfigurationChecks.requireNotBlank(platformMigration.getBaselineVersion(),
				"holon.tenant.data.platform-migration.baseline-version");

		// The shared-schema run exists only under SHARED, and only while it is switched on: outside
		// those two cases nothing reads these names, and rejecting them would fail a deployment over a
		// value it never uses.
		if (schemaStrategy == TenantSchemaStrategy.SHARED && sharedMigration.isEnabled()) {
			ConfigurationChecks.requireNotBlank(sharedMigration.getHistoryTable(),
					"holon.tenant.data.shared-migration.history-table");
			ConfigurationChecks.requireNotBlank(sharedMigration.getBaselineVersion(),
					"holon.tenant.data.shared-migration.baseline-version");
			// Under SHARED both framework runs target the same schema, and the shipped platform and
			// tenant scripts both start at V1: one history table holding both makes Flyway refuse to
			// start ("Found more than one migration with version 1") - the collision the separate
			// histories exist to prevent.
			ConfigurationChecks.require(
					!sharedMigration.getHistoryTable().equalsIgnoreCase(platformMigration.getHistoryTable()),
					"holon.tenant.data.shared-migration.history-table",
					"must differ from holon.tenant.data.platform-migration.history-table",
					sharedMigration.getHistoryTable());
			ConfigurationChecks.require(
					!"flyway_schema_history".equalsIgnoreCase(sharedMigration.getHistoryTable()),
					"holon.tenant.data.shared-migration.history-table",
					"must not be Flyway's own default table, because the application's own history would then hold the framework's versions and collide with its own numbering",
					sharedMigration.getHistoryTable());
		}
	}

	@Override
	public void afterPropertiesSet() {
		validate();
	}
}

