package com.holonplatform.multitenant.data.config;

import com.holonplatform.multitenant.config.ConfigurationChecks;
import com.holonplatform.multitenant.data.DatabaseDialect;
import com.holonplatform.multitenant.data.TenantSchemaStrategy;
import com.holonplatform.multitenant.data.migration.PlatformSchemaInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

	private static final Logger log = LoggerFactory.getLogger(TenantDataProperties.class);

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

	/**
	 * Schema the platform/bootstrap connection is switched to, instead of the database's own
	 * default schema. Default: {@code null} (the database default, which is what this framework
	 * has always used).
	 *
	 * <p>Set it to keep operator data — the tenant registry, the framework's platform tables and
	 * the operator tables (audit, billing and quota) — in one schema of its own while every tenant
	 * keeps a schema of its own. The default provider creates the schema on first use if it does
	 * not exist; an application whose database user may not run DDL creates it itself.
	 *
	 * <p>Under {@link TenantSchemaStrategy#SCHEMA_PER_TENANT} — where no tenant schema could hold
	 * the operator tables — it defaults to
	 * {@link com.holonplatform.multitenant.PlatformSchema#MARKER} and a warning says so. Ignored
	 * for routing under {@link TenantSchemaStrategy#DATABASE_PER_TENANT}, where each tenant
	 * database keeps its own operator tables.
	 *
	 * <p>It must not be a name {@link com.holonplatform.multitenant.data.SchemaNameResolver}
	 * would produce for a tenant, or that tenant's data and the platform's would share a schema.
	 */
	private String platformSchema;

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

	public String getPlatformSchema() { return platformSchema; }
	public void setPlatformSchema(String platformSchema) { this.platformSchema = platformSchema; }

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
	 */
	public void validate() {
		applyPlatformSchemaDefault();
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
		// The platform schema name ends up inside DDL and connection-init SQL, where it cannot be
		// parameterised: it has to be a safe identifier, exactly like a tenant schema name.
		if (platformSchema != null) {
			ConfigurationChecks.requireNotBlank(platformSchema, "holon.tenant.data.platform-schema");
			try {
				DatabaseDialect.requireSafeSchemaName(platformSchema);
			} catch (IllegalArgumentException e) {
				throw new IllegalStateException("Invalid configuration: holon.tenant.data.platform-schema "
						+ e.getMessage(), e);
			}
		}

		ConfigurationChecks.requireNotBlank(platformMigration.getHistoryTable(),
				"holon.tenant.data.platform-migration.history-table");
		ConfigurationChecks.requireNotBlank(platformMigration.getBaselineVersion(),
				"holon.tenant.data.platform-migration.baseline-version");
	}

	/**
	 * Gives a schema-per-tenant deployment the platform schema its operator tables need.
	 *
	 * <p>Audit, billing and quota are operator data: one copy for every tenant, in the platform
	 * schema, addressed with a schema-qualified name. No tenant schema can hold them, so a
	 * schema-per-tenant deployment must have one — and the documented name is
	 * {@link com.holonplatform.multitenant.PlatformSchema#MARKER}. Defaulting it (rather than
	 * failing startup) keeps every deployment that never set the property working; the warning
	 * says where the operator tables now live, because a deployment that already had them in its
	 * tenant schemas will not find those rows there.
	 *
	 * <p>{@code SHARED} and {@code DATABASE_PER_TENANT} keep their operator tables in the shared
	 * schema and in each tenant database respectively, so neither gets a default.
	 */
	private void applyPlatformSchemaDefault() {
		if (schemaStrategy == TenantSchemaStrategy.SCHEMA_PER_TENANT
				&& (platformSchema == null || platformSchema.isBlank())) {
			platformSchema = com.holonplatform.multitenant.PlatformSchema.MARKER;
			log.warn("holon.tenant.data.platform-schema is not set, so audit, billing and quota tables "
					+ "are created once for every tenant in the '{}' schema and addressed there. Set the "
					+ "property to name a different schema. Operator rows a deployment already kept in its "
					+ "tenant schemas are not migrated.", platformSchema);
		}
	}

	@Override
	public void afterPropertiesSet() {
		validate();
	}
}

