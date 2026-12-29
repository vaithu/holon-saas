package com.holonplatform.multitenant.data.datasource;

import com.holonplatform.jdbc.TenantDataSourceProvider;
import com.holonplatform.multitenant.data.DatabaseDialect;
import com.holonplatform.multitenant.data.SchemaInitSqlProvider;
import com.holonplatform.multitenant.data.SchemaNameResolver;
import com.holonplatform.multitenant.data.TenantDataSourceCreationException;
import com.holonplatform.multitenant.data.config.TenantDataProperties;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.metrics.micrometer.MicrometerMetricsTrackerFactory;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A {@link TenantDataSourceProvider} for the {@code SCHEMA_PER_TENANT} strategy.
 *
 * <p>Creates a dedicated HikariCP pool for each tenant. All pools connect to
 * the <em>same</em> database but use the dialect-specific connection-init SQL
 * (e.g. {@code SET search_path TO tenant_acme} for PostgreSQL) to switch the
 * active schema at checkout time.
 *
 * <h2>Pool isolation guarantee</h2>
 * <p>Because each tenant has its own pool, connections never escape to a different
 * tenant's schema — even under concurrent load or connection recycling.
 *
 * <h2>Bootstrap / no-tenant connections</h2>
 * <p>{@link #getDataSource(String)} accepts {@code null} — following
 * {@code com.holonplatform.jdbc.TenantDataSourceProvider}'s own convention — to mean
 * "the platform/bootstrap connection" (e.g. reading the platform-schema {@code tenant}
 * table, or running startup Flyway migrations). No {@code connectionInitSql} is applied
 * in that case, so the connection lands on the database's default schema.
 *
 * <h2>A named platform schema</h2>
 * <p>When {@link #setPlatformSchema(String)} names one, the platform connection is switched to
 * that schema instead of the database default, and the schema is created first if it does not
 * exist. This is what keeps operator data (the tenant registry, the framework's platform tables,
 * and — once they are split out — audit, billing and quota) in one schema of its own while every
 * tenant keeps a schema of its own. Tenant pools are unaffected.
 *
 * <h2>Metrics (optional)</h2>
 * <p>When {@link #setMeterRegistry(MeterRegistry)} is called (auto-wired by
 * {@code TenantDataAutoConfiguration} whenever a {@code MeterRegistry} bean is present —
 * e.g. via {@code spring-boot-starter-actuator}), every pool created afterwards publishes
 * HikariCP's standard {@code hikaricp.*} metrics per tenant pool. Without this, hundreds of
 * dynamically-created per-tenant pools would otherwise be a complete observability blind
 * spot — pool exhaustion or connection starvation for a specific tenant would be invisible
 * until it surfaced as request timeouts.
 *
 * <h2>Configuration</h2>
 * <pre>{@code
 * @Bean
 * public TenantDataSourceProvider tenantDataSourceProvider(
 *         HikariDataSource master,
 *         SchemaNameResolver schemaNames,
 *         SchemaInitSqlProvider initSql,
 *         TenantDataProperties properties) {
 *
 *     return SchemaPerTenantDataSourceProvider.from(master, schemaNames, initSql, properties);
 * }
 * }</pre>
 */
public class SchemaPerTenantDataSourceProvider implements TenantDataSourceProvider {

	private static final Logger log = LoggerFactory.getLogger(SchemaPerTenantDataSourceProvider.class);

	private final HikariConfig         baseConfig;
	private final SchemaNameResolver   schemaNameResolver;
	private final SchemaInitSqlProvider initSqlProvider;

	/** Maximum connections per tenant pool. Overridable via {@link #setMaxPoolSize(int)}. */
	private int  maxPoolSize  = 5;
	/** Idle timeout (ms) for pool connections. Overridable via {@link #setIdleTimeoutMs(long)}. */
	private long idleTimeoutMs = 300_000L;
	/** Max lifetime (ms) for pool connections. Overridable via {@link #setMaxLifetimeMs(long)}. */
	private long maxLifetimeMs = 1_800_000L;
	/**
	 * Optional Micrometer registry. When set (see {@link #setMeterRegistry(MeterRegistry)}),
	 * every pool created from this point on is wired with HikariCP's own
	 * {@link MicrometerMetricsTrackerFactory}, exposing the standard {@code hikaricp.*} metrics
	 * (active/idle/pending connections, connection acquisition/usage timers) per tenant pool
	 * (tagged by {@code pool = tenant-<tenantId>}) through whatever {@code MeterRegistry} the
	 * application already has (Actuator/Prometheus, etc.) — no bespoke metrics code needed.
	 */
	private MeterRegistry meterRegistry;

	/**
	 * Schema the platform/bootstrap connection is switched to; {@code null} (the default) keeps the
	 * database's own default schema. See {@link #setPlatformSchema(String)}.
	 */
	private String platformSchema;

	/** Dialect used to create {@link #platformSchema} when it does not exist yet. */
	private DatabaseDialect platformSchemaDialect;

	/** Whether {@link #platformSchema} has already been created by this provider. */
	private final AtomicBoolean platformSchemaCreated = new AtomicBoolean();

	/**
	 * Creates a provider that derives pool configuration from the supplied master
	 * HikariDataSource.
	 *
	 * @param masterDataSource  the base datasource whose connection config is inherited;
	 *                          must be a {@link HikariDataSource}
	 * @param schemaNameResolver maps tenant IDs to schema names
	 * @param initSqlProvider   generates the schema-switch SQL
	 */
	public SchemaPerTenantDataSourceProvider(HikariDataSource masterDataSource,
			SchemaNameResolver schemaNameResolver,
			SchemaInitSqlProvider initSqlProvider) {
		Objects.requireNonNull(masterDataSource, "masterDataSource must not be null");
		this.schemaNameResolver = Objects.requireNonNull(schemaNameResolver, "schemaNameResolver must not be null");
		this.initSqlProvider    = Objects.requireNonNull(initSqlProvider, "initSqlProvider must not be null");

		// Derive base config from the master pool. Connection properties (TLS options,
		// socket timeouts, application_name, ...), read-only mode and catalog/schema are
		// part of the master's connection contract; dropping them on per-tenant pools used to
		// connect tenants without TLS even though the master connection required it.
		this.baseConfig = new HikariConfig();
		baseConfig.setJdbcUrl(masterDataSource.getJdbcUrl());
		baseConfig.setUsername(masterDataSource.getUsername());
		baseConfig.setPassword(masterDataSource.getPassword());
		baseConfig.setDriverClassName(masterDataSource.getDriverClassName());
		copyMasterProperties(masterDataSource, baseConfig);
	}

	private static void copyMasterProperties(HikariDataSource master, HikariConfig target) {
		Properties masterProps = master.getDataSourceProperties();
		if (masterProps != null && !masterProps.isEmpty()) {
			Properties copy = new Properties();
			copy.putAll(masterProps);
			target.setDataSourceProperties(copy);
		}
		target.setReadOnly(master.isReadOnly());
		if (master.getCatalog() != null) {
			target.setCatalog(master.getCatalog());
		}
		if (master.getSchema() != null) {
			target.setSchema(master.getSchema());
		}
		if (master.getTransactionIsolation() != null) {
			target.setTransactionIsolation(master.getTransactionIsolation());
		}
	}

	/**
	 * Creates a provider using an explicit JDBC URL, username, and password.
	 *
	 * @param jdbcUrl           base JDBC connection URL
	 * @param username          database username
	 * @param password          database password
	 * @param schemaNameResolver resolves tenant IDs to schema names
	 * @param initSqlProvider   generates the schema-switch SQL
	 */
	public SchemaPerTenantDataSourceProvider(String jdbcUrl,
			String username,
			String password,
			SchemaNameResolver schemaNameResolver,
			SchemaInitSqlProvider initSqlProvider) {
		Objects.requireNonNull(jdbcUrl, "jdbcUrl must not be null");
		this.schemaNameResolver = Objects.requireNonNull(schemaNameResolver, "schemaNameResolver must not be null");
		this.initSqlProvider    = Objects.requireNonNull(initSqlProvider, "initSqlProvider must not be null");

		this.baseConfig = new HikariConfig();
		baseConfig.setJdbcUrl(jdbcUrl);
		baseConfig.setUsername(username);
		baseConfig.setPassword(password);
	}

	/**
	 * Convenience factory that also applies the pool-tuning values declared in
	 * {@link TenantDataProperties} ({@code poolMaxSize}, {@code poolIdleTimeoutMs},
	 * {@code poolMaxLifetimeMs}), so applications don't have to call each setter by hand.
	 *
	 * @param masterDataSource   the base datasource whose connection config is inherited
	 * @param schemaNameResolver maps tenant IDs to schema names
	 * @param initSqlProvider    generates the schema-switch SQL
	 * @param properties         pool-tuning configuration
	 * @return a configured provider
	 */
	public static SchemaPerTenantDataSourceProvider from(
			HikariDataSource masterDataSource,
			SchemaNameResolver schemaNameResolver,
			SchemaInitSqlProvider initSqlProvider,
			TenantDataProperties properties) {
		Objects.requireNonNull(properties, "properties must not be null");
		SchemaPerTenantDataSourceProvider provider =
				new SchemaPerTenantDataSourceProvider(masterDataSource, schemaNameResolver, initSqlProvider);
		provider.setMaxPoolSize(properties.getPoolMaxSize());
		provider.setIdleTimeoutMs(properties.getPoolIdleTimeoutMs());
		provider.setMaxLifetimeMs(properties.getPoolMaxLifetimeMs());
		provider.setPlatformSchema(properties.getPlatformSchema());
		provider.setPlatformSchemaDialect(properties.getDialect());

		// Startup connection-budget check: maxPools × poolMaxSize is the worst-case number
		// of connections this registry can open against the database. Exceeding the database's
		// max_connections turns a capacity mistake into an outage, so surface it immediately.
		long maxTotal = properties.getMaxTotalConnections();
		long worstCase = (long) properties.getMaxPools() * properties.getPoolMaxSize();
		if (maxTotal > 0 && worstCase > maxTotal) {
			log.warn("Tenant pool connection budget exceeded: maxPools ({}) × poolMaxSize ({}) = {} "
					+ "connections, above holon.tenant.data.max-total-connections ({}). Lower max-pools "
					+ "or pool-max-size, raise the budget, or front the database with a connection pooler.",
					properties.getMaxPools(), properties.getPoolMaxSize(), worstCase, maxTotal);
		}
		return provider;
	}

	/**
	 * Sets the maximum number of connections in each per-tenant pool.
	 * Default: {@code 5}. For 10k users with 1000 active tenants this yields ~5000
	 * total connections; use PgBouncer to multiplex these.
	 */
	public void setMaxPoolSize(int maxPoolSize) {
		this.maxPoolSize = maxPoolSize;
	}

	/** Sets the idle timeout (ms) for pool connections above the minimum idle count. Default: 300 000 ms. */
	public void setIdleTimeoutMs(long idleTimeoutMs) {
		this.idleTimeoutMs = idleTimeoutMs;
	}

	/** Sets the max lifetime (ms) for pool connections — a hard cap avoiding DB-side timeouts. Default: 1 800 000 ms. */
	public void setMaxLifetimeMs(long maxLifetimeMs) {
		this.maxLifetimeMs = maxLifetimeMs;
	}

	/**
	 * Sets the {@link MeterRegistry} used to publish per-pool HikariCP metrics.
	 * When not set (the default), pools are created without Micrometer instrumentation —
	 * exactly today's behavior.
	 *
	 * @param meterRegistry the registry to publish {@code hikaricp.*} metrics to, or
	 *                      {@code null} to disable metrics again
	 */
	public void setMeterRegistry(MeterRegistry meterRegistry) {
		this.meterRegistry = meterRegistry;
	}

	/**
	 * Names the schema the platform/bootstrap connection ({@code getDataSource(null)}) is switched
	 * to. {@code null} (the default) keeps the database's own default schema, which is what this
	 * provider has always done.
	 *
	 * <p>The schema is created on first use if it does not exist, through a short-lived connection
	 * that carries no schema-switch SQL — the platform pool's own init SQL would fail against a
	 * schema that is not there yet.
	 *
	 * @param platformSchema the platform schema name, or {@code null} for the database default
	 */
	public void setPlatformSchema(String platformSchema) {
		this.platformSchema = platformSchema;
	}

	/**
	 * Sets the dialect used to create the platform schema. Required when a platform schema is
	 * named; without it the provider cannot create the schema and says so instead of opening a
	 * connection that fails on its init SQL.
	 *
	 * @param platformSchemaDialect the dialect, or {@code null} when no platform schema is named
	 */
	public void setPlatformSchemaDialect(DatabaseDialect platformSchemaDialect) {
		this.platformSchemaDialect = platformSchemaDialect;
	}

	@Override
	public DataSource getDataSource(String tenantId) {
		try {
			HikariConfig config = newPoolConfig();

			// tenantId == null means "platform/bootstrap connection" (see class javadoc) —
			// no schema-switch SQL is applied, the connection lands on the default schema.
			if (tenantId != null) {
				String schemaName = schemaNameResolver.resolveSchema(tenantId);
				config.setConnectionInitSql(initSqlProvider.buildInitSql(schemaName));
				config.setPoolName("tenant-" + tenantId);
			} else {
				config.setPoolName("platform-master");
				if (platformSchema != null) {
					// Created before this pool's first connection is handed out: the init SQL below
					// would fail against a schema that is not there yet.
					ensurePlatformSchemaExists();
					config.setConnectionInitSql(initSqlProvider.buildInitSql(platformSchema));
				}
			}

			// ── Pool sizing ──────────────────────────────────────────────────
			// Start with 1 idle connection so the first user gets a connection
			// immediately (no pool warm-up delay). HikariCP scales up to
			// maxPoolSize on demand, which is far better than blocking the
			// very first request while maxPoolSize connections are established.
			config.setMaximumPoolSize(maxPoolSize);
			config.setMinimumIdle(1);

			// ── Timeouts ─────────────────────────────────────────────────────
			// Fail fast under overload rather than queuing indefinitely.
			config.setConnectionTimeout(30_000);   // 30 s — max wait for connection from pool
			config.setValidationTimeout(5_000);    //  5 s — max time to validate a connection
			// Aggressively reclaim truly idle connections.
			config.setIdleTimeout(idleTimeoutMs);
			config.setMaxLifetime(maxLifetimeMs);

			// ── Keep-alive ───────────────────────────────────────────────────
			// Send a cheap keep-alive query when a connection has been idle for
			// 60 s to prevent the DB / LB from silently dropping it.
			config.setKeepaliveTime(60_000);

			// ── Metrics (optional) ───────────────────────────────────────────
			// If a MeterRegistry is configured, every pool self-reports the standard
			// hikaricp.* metrics (active/idle/pending connections, acquisition/usage
			// timers) tagged with this pool's name — this is what makes per-tenant pool
			// exhaustion/starvation visible instead of a silent capacity ceiling.
			if (meterRegistry != null) {
				config.setMetricsTrackerFactory(new MicrometerMetricsTrackerFactory(meterRegistry));
			}

			return createPool(config);
		} catch (TenantDataSourceCreationException e) {
			// Already says what went wrong and what to do about it; wrapping it again would bury
			// that under "Failed to create DataSource for tenant 'null'".
			throw e;
		} catch (Exception e) {
			throw new TenantDataSourceCreationException(tenantId,
					"Failed to create DataSource for tenant '" + tenantId + "'", e);
		}
	}

	/**
	 * A pool configuration carrying the master's connection contract and nothing else: no pool
	 * name, no schema-switch SQL, no sizing. Every pool this provider builds starts from this.
	 */
	private HikariConfig newPoolConfig() {
		HikariConfig config = new HikariConfig();
		config.setJdbcUrl(baseConfig.getJdbcUrl());
		config.setUsername(baseConfig.getUsername());
		config.setPassword(baseConfig.getPassword());
		if (baseConfig.getDriverClassName() != null) {
			config.setDriverClassName(baseConfig.getDriverClassName());
		}
		// The master connection contract (TLS/connection properties, read-only, catalog/schema,
		// transaction isolation) is part of how this application is allowed to talk to the
		// database; dropping it on per-tenant pools used to connect tenants without TLS even
		// though the master connection required it.
		Properties baseProps = baseConfig.getDataSourceProperties();
		if (baseProps != null && !baseProps.isEmpty()) {
			Properties copy = new Properties();
			copy.putAll(baseProps);
			config.setDataSourceProperties(copy);
		}
		config.setReadOnly(baseConfig.isReadOnly());
		if (baseConfig.getCatalog() != null) {
			config.setCatalog(baseConfig.getCatalog());
		}
		if (baseConfig.getSchema() != null) {
			config.setSchema(baseConfig.getSchema());
		}
		if (baseConfig.getTransactionIsolation() != null) {
			config.setTransactionIsolation(baseConfig.getTransactionIsolation());
		}
		return config;
	}

	/**
	 * Creates {@link #platformSchema} once, through a short-lived pool that carries no
	 * schema-switch SQL.
	 *
	 * <p>Failures are loud on purpose: an application whose database user may not run DDL has to
	 * create the schema itself, and the first thing it would otherwise see is an init-SQL error
	 * from the platform pool that names no schema and no cause.
	 */
	private void ensurePlatformSchemaExists() {
		if (platformSchemaCreated.get()) {
			return;
		}
		if (platformSchemaDialect == null) {
			throw new TenantDataSourceCreationException(null,
					"A platform schema ('" + platformSchema + "') is configured, but no DatabaseDialect was "
							+ "given to this provider, so the schema cannot be created. Call "
							+ "setPlatformSchemaDialect(...), or create the schema yourself and switch the platform "
							+ "connection to it.");
		}
		Optional<String> createSql = platformSchemaDialect.buildCreateSchemaSql(platformSchema);
		if (createSql.isEmpty()) {
			throw new TenantDataSourceCreationException(null,
					"Dialect " + platformSchemaDialect + " has no create-schema SQL, so the platform schema '"
							+ platformSchema + "' cannot be created by the framework. Create it yourself (for Oracle a "
							+ "schema is a database user) before the application starts.");
		}
		HikariConfig config = newPoolConfig();
		config.setPoolName("platform-schema-bootstrap");
		config.setMaximumPoolSize(1);
		config.setMinimumIdle(0);
		config.setConnectionTimeout(30_000);
		try (HikariDataSource bootstrap = createPool(config);
				Connection connection = bootstrap.getConnection();
				Statement statement = connection.createStatement()) {
			statement.execute(createSql.get());
			platformSchemaCreated.set(true);
			log.info("Platform schema '{}' is present", platformSchema);
		} catch (Exception e) {
			throw new TenantDataSourceCreationException(null,
					"Could not create the platform schema '" + platformSchema + "'. The platform connection "
							+ "is switched to it, so nothing that runs in platform scope can work without it. Create "
							+ "the schema with a user that may run DDL, or unset "
							+ "holon.tenant.data.platform-schema to keep the database default schema.", e);
		}
	}

	/**
	 * Instantiates the HikariCP pool for a tenant. Protected so tests can capture the built
	 * {@link HikariConfig} without opening a real database connection.
	 */
	protected HikariDataSource createPool(HikariConfig config) {
		return new HikariDataSource(config);
	}
}

