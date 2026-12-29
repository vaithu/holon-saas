package com.holonplatform.multitenant.data.migration;

import com.holonplatform.multitenant.data.DatabaseDialect;
import com.holonplatform.multitenant.data.SchemaNameResolver;
import com.holonplatform.multitenant.data.TenantDataSourceRegistry;
import com.holonplatform.multitenant.data.TenantSchemaStrategy;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;

import javax.sql.DataSource;
import java.sql.Connection;
import java.time.Instant;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Orchestrates Flyway database migrations for tenant schemas.
 *
 * <p>For the {@code SCHEMA_PER_TENANT} strategy, this class:
 * <ol>
 *   <li>Ensures the tenant's schema exists (see {@link #setDialect(DatabaseDialect)} /
 *       {@link #setAutoCreateSchema(boolean)}) — <strong>required</strong> when schema
 *       switching is done via {@code connectionInitSql} (e.g. {@code SET SCHEMA x} on H2,
 *       {@code SET search_path TO x} on PostgreSQL): the pool's very first connection runs
 *       that init SQL eagerly, before Flyway ever gets a chance to create the schema
 *       itself, so the schema must already exist beforehand or pool creation fails.</li>
 *   <li>Runs Flyway migrations against the tenant's DataSource.</li>
 *   <li>Publishes a {@link TenantMigrationCompletedEvent} on success.</li>
 * </ol>
 *
 * <h2>Failure cleanup</h2>
 * <p>A failed Flyway run would otherwise leave behind a schema with a partial Flyway history
 * and a cached pool pointing at it. With {@code baselineOnMigrate(true)} the next attempt
 * would then baseline the half-built schema and fail on "already exists" on replay. The run
 * therefore records whether <em>it</em> created the schema; on failure it evicts the tenant
 * pool and, only if this run created it, drops the schema before re-throwing.
 *
 * <h2>Strategies</h2>
 * <p>The steps above describe {@link TenantSchemaStrategy#SCHEMA_PER_TENANT} (the default,
 * also used by every caller that constructs this class directly without setting a strategy).
 * Under {@link TenantSchemaStrategy#DATABASE_PER_TENANT} each tenant owns a database supplied
 * through the application's {@code TenantDataSourceProvider}: the framework creates no schema
 * on the platform/bootstrap connection, ignores {@code auto-create-schema}, and runs Flyway
 * against the tenant DataSource's default schema. {@link #dropSchema(String)} then only evicts
 * the cached tenant DataSource — the application owns the database lifecycle. {@code SHARED}
 * has no per-tenant schema, so there is nothing for this initializer to provision per tenant and
 * {@code dropSchema} only evicts the cached DataSource as well. {@link #canDropSchema()} answers
 * that question for callers that treat a schema drop as an erasure participant.
 *
 * <p>Under {@link TenantSchemaStrategy#SHARED} {@link #migrate(String)} provisions nothing at all:
 * no schema, no per-tenant pool, no Flyway run. Creating a per-tenant schema there would produce
 * tables the shared connection never reads and that nothing drops at offboarding, so the tenant
 * would keep unreachable, unerased data.
 *
 * <h2>Migration SQL location</h2>
 * <p>Default: {@code classpath:db/tenant-migration}. Override via
 * {@link #setMigrationLocations(String...)}.
 *
 * <h2>Idempotency</h2>
 * <p>Flyway's checksum-based migration tracking makes this safe to call multiple times
 * for the same tenant (e.g. on every application restart).
 *
 * <h2>New-tenant onboarding</h2>
 * <pre>{@code
 * @Service
 * public class TenantOnboardingService {
 *
 *     private final TenantSchemaInitializer initializer;
 *
 *     public void onboard(String tenantId) {
 *         initializer.migrate(tenantId);
 *         // ... create admin user, seed data
 *     }
 * }
 * }</pre>
 */
public class TenantSchemaInitializer {

	private static final Logger log = LoggerFactory.getLogger(TenantSchemaInitializer.class);

	private final TenantDataSourceRegistry registry;
	private final SchemaNameResolver schemaNameResolver;

	/** Flyway SQL migration locations. */
	private String[] migrationLocations = {"classpath:db/tenant-migration"};

	/**
	 * The classpath location of the operator tables (audit, billing, quota) in their per-tenant
	 * shape. Added to the tenant locations under
	 * {@link com.holonplatform.multitenant.data.TenantSchemaStrategy#DATABASE_PER_TENANT} only,
	 * where every tenant owns a database and therefore keeps its own operator rows; every other
	 * strategy creates them once, in platform scope, from {@code db/platform-migration}.
	 */
	public static final String OPERATOR_TABLES_LOCATION = "classpath:db/tenant-operator-tables";

	/** Flyway placeholders; empty by default. See {@link #setPlaceholders(Map)}. */
	private Map<String, String> placeholders = Map.of();

	

	/** Whether to call {@code baselineOnMigrate} for pre-existing schemas. */
	private boolean baselineOnMigrate = true;

	/**
	 * SQL dialect used to derive create-schema DDL. {@code null} (the default) disables
	 * automatic schema creation entirely, regardless of {@link #autoCreateSchema}.
	 */
	private DatabaseDialect dialect;

	/**
	 * Whether to create the tenant's schema automatically (via a bootstrap/platform
	 * connection) before running Flyway. Default: {@code true}. Has no effect unless
	 * {@link #dialect} is also set, and applies to
	 * {@link TenantSchemaStrategy#SCHEMA_PER_TENANT} only: under
	 * {@link TenantSchemaStrategy#DATABASE_PER_TENANT} the tenant database already owns its
	 * schema and no platform-side DDL is run.
	 */
	private boolean autoCreateSchema = true;

	/**
	 * Data isolation strategy this initializer runs under. Default:
	 * {@link TenantSchemaStrategy#SCHEMA_PER_TENANT}, keeping hand-constructed instances on
	 * the behaviour they had before the strategy was known here.
	 */
	private TenantSchemaStrategy strategy = TenantSchemaStrategy.SCHEMA_PER_TENANT;

	/**
	 * Optional source of tenant ids for {@link #migrateAll()}. Because the pool registry is
	 * lazy (empty at startup), {@code migrateAll()} cannot enumerate tenants from it; the
	 * application (or auto-configuration) supplies the tenant repository's ids here, or calls
	 * {@link #migrateAll(Collection)} with an explicit list.
	 */
	private Supplier<Collection<String>> tenantIdProvider;

	/** Optional Spring event publisher. */
	private ApplicationEventPublisher eventPublisher;

	/**
	 * Whether the "SHARED provisions nothing" warning has already been logged. A startup
	 * {@link #migrateAll()} over thousands of tenants would otherwise repeat it per tenant.
	 */
	private final AtomicBoolean sharedWarningLogged = new AtomicBoolean();

	/**
	 * What this initializer has done since it was created, for health checks and diagnostics.
	 * Updated atomically per outcome; the counters are per instance and reset on restart.
	 */
	private final AtomicReference<TenantMigrationStatus> status =
			new AtomicReference<>(TenantMigrationStatus.empty());

	/**
	 * Creates a new initializer.
	 *
	 * @param registry          tenant DataSource registry; must not be null
	 * @param schemaNameResolver tenant ID → schema name mapping; must not be null
	 */
	public TenantSchemaInitializer(
			TenantDataSourceRegistry registry,
			SchemaNameResolver schemaNameResolver) {
		this.registry = Objects.requireNonNull(registry, "registry must not be null");
		this.schemaNameResolver = Objects.requireNonNull(schemaNameResolver, "schemaNameResolver must not be null");
	}

	// -------------------------------------------------------------------------
	// Configuration
	// -------------------------------------------------------------------------

	/** Sets the Flyway migration file locations. Default: {@code classpath:db/tenant-migration}. */
	public void setMigrationLocations(String... locations) {
		Objects.requireNonNull(locations, "locations must not be null");
		if (locations.length == 0) {
			throw new IllegalArgumentException("At least one migration location is required");
		}
		this.migrationLocations = locations;
	}

	/**
	 * Sets the Flyway placeholders for the tenant migrations. The framework's own tenant scripts
	 * need none — the operator tables are created by the platform migration, not by a tenant
	 * script — but an application may add its own.
	 *
	 * @param placeholders the placeholders; {@code null} clears them
	 */
	public void setPlaceholders(Map<String, String> placeholders) {
		this.placeholders = placeholders == null ? Map.of() : Map.copyOf(placeholders);
	}

	/** Controls {@code baselineOnMigrate}. Default: {@code true}. */
	public void setBaselineOnMigrate(boolean baselineOnMigrate) {
		this.baselineOnMigrate = baselineOnMigrate;
	}

	/**
	 * Sets the SQL dialect used to derive create-schema DDL, executed via a bootstrap
	 * connection ({@code registry.getDataSource(null)}) before Flyway runs. Required for
	 * automatic schema creation to take effect — see {@link #setAutoCreateSchema(boolean)}.
	 */
	public void setDialect(DatabaseDialect dialect) {
		this.dialect = dialect;
	}

	/**
	 * Controls whether the tenant's schema is created automatically before migration.
	 * Default: {@code true}. Has no effect unless {@link #setDialect(DatabaseDialect)} is
	 * also set, and applies to {@link TenantSchemaStrategy#SCHEMA_PER_TENANT} only — see
	 * {@link #setStrategy(TenantSchemaStrategy)}.
	 */
	public void setAutoCreateSchema(boolean autoCreateSchema) {
		this.autoCreateSchema = autoCreateSchema;
	}

	/**
	 * Sets the data isolation strategy this initializer runs under. Default:
	 * {@link TenantSchemaStrategy#SCHEMA_PER_TENANT}.
	 *
	 * <p>Under {@link TenantSchemaStrategy#DATABASE_PER_TENANT} the tenant database is
	 * provisioned by the application: auto-create-schema is not applied, Flyway migrates the
	 * tenant connection's default schema, and {@link #dropSchema(String)} only evicts the
	 * tenant's cached DataSource. Under {@link TenantSchemaStrategy#SHARED} {@link #migrate(String)}
	 * provisions nothing — see the class Javadoc.
	 */
	public void setStrategy(TenantSchemaStrategy strategy) {
		this.strategy = Objects.requireNonNull(strategy, "strategy must not be null");
	}

	/** Returns the data isolation strategy this initializer runs under. */
	public TenantSchemaStrategy getStrategy() {
		return strategy;
	}

	/**
	 * What this initializer has done since it was created: how many tenant migrations
	 * succeeded, failed or were skipped because the strategy is {@code SHARED}, plus the most
	 * recent success and failure.
	 *
	 * <p>This is observability, not a ledger: the counters describe this JVM and reset on
	 * restart. It exists because a failed tenant migration is otherwise invisible — the pool is
	 * evicted, the tenant simply stops working, and nothing outside the logs says why.
	 *
	 * @return the migration state; never {@code null}
	 */
	public TenantMigrationStatus migrationStatus() {
		return status.get();
	}

	/**
	 * Whether {@link #dropSchema(String)} actually erases a tenant's data.
	 *
	 * <p>{@code true} only for {@link TenantSchemaStrategy#SCHEMA_PER_TENANT}, the one strategy
	 * where a tenant's data lives in a schema this initializer can drop. It is {@code false}
	 * under {@link TenantSchemaStrategy#DATABASE_PER_TENANT} (the tenant's database belongs to
	 * the application) and under {@link TenantSchemaStrategy#SHARED} (there is no per-tenant
	 * schema at all — a {@code DROP SCHEMA tenant_<id>} would be a no-op). Callers that treat a
	 * schema drop as an erasure participant — tenant deletion and offboarding — must ask this
	 * instead of assuming that a registered initializer can erase data, otherwise a tenant would
	 * be recorded as purged while its rows are untouched.
	 *
	 * @return {@code true} when {@code dropSchema} drops a schema that holds tenant data
	 */
	public boolean canDropSchema() {
		return strategy == TenantSchemaStrategy.SCHEMA_PER_TENANT;
	}

	/**
	 * Sets the source of tenant ids used by {@link #migrateAll()}. Typically wired to the
	 * tenant repository by auto-configuration. Without a provider, {@link #migrateAll()} logs
	 * a warning and migrates nothing; use {@link #migrateAll(Collection)} for an explicit list.
	 */
	public void setTenantIdProvider(Supplier<Collection<String>> tenantIdProvider) {
		this.tenantIdProvider = tenantIdProvider;
	}

	/** Wires the optional Spring event publisher. */
	public void setEventPublisher(ApplicationEventPublisher eventPublisher) {
		this.eventPublisher = eventPublisher;
	}

	// -------------------------------------------------------------------------
	// Public API
	// -------------------------------------------------------------------------

	/**
	 * Provisions (when applicable) and migrates the tenant's data store.
	 *
	 * <p>For {@code SCHEMA_PER_TENANT} the tenant schema is created first when
	 * {@link #setAutoCreateSchema(boolean)} and {@link #setDialect(DatabaseDialect)} allow it,
	 * then Flyway runs against that schema. For {@code DATABASE_PER_TENANT} the tenant database
	 * is selected by the application's provider and already owns its schema: no platform-side
	 * DDL runs and Flyway migrates the tenant DataSource's default schema.
	 *
	 * @param tenantId the tenant to migrate; must not be null
	 * @throws TenantMigrationException if migration fails (after evicting the pool and,
	 *         for a schema this run created under {@code SCHEMA_PER_TENANT}, dropping it)
	 */
	public void migrate(String tenantId) {
		Objects.requireNonNull(tenantId, "tenantId must not be null");

		if (strategy == TenantSchemaStrategy.SHARED) {
			// Nothing to provision: every tenant shares one schema, and the runtime router never
			// asks for a per-tenant connection. Creating a tenant_<id> schema here would build
			// tables no query ever reads and that nothing drops at offboarding (canDropSchema()
			// is false under SHARED), so a tenant would be left with unreachable, unerased data.
			if (sharedWarningLogged.compareAndSet(false, true)) {
				log.warn("Strategy is SHARED — no tenant schema was created and no tenant migration was "
						+ "run for tenant '{}'. Tenants share one schema, so the framework's tenant tables "
						+ "are not provisioned per tenant; an application that uses them under SHARED must "
						+ "migrate them into the shared schema itself and scope every query by tenant_id "
						+ "(the framework adds no discriminator).", tenantId);
			} else {
				log.debug("Strategy is SHARED — skipping tenant migration for '{}'", tenantId);
			}
			recordSkippedShared();
			return;
		}

		boolean databasePerTenant = strategy == TenantSchemaStrategy.DATABASE_PER_TENANT;
		// Migration target for SCHEMA_PER_TENANT, and the log/event/exception label for both
		// strategies. Under DATABASE_PER_TENANT it is overwritten below with the tenant
		// database's own default schema once the tenant DataSource is known.
		String schema = schemaNameResolver.resolveSchema(tenantId);

		boolean createdSchema = false;
		try {
			DataSource tenantDs;
			if (databasePerTenant) {
				// Database-per-tenant: the provider's DataSource already points at this tenant's
				// own database, so SchemaNameResolver (a schema-per-tenant concept) and
				// autoCreateSchema (which runs DDL on the platform/bootstrap connection) must not
				// be applied — that would create a schema in a database the tenant does not own
				// or target a schema its application connections never use.
				tenantDs = registry.getDataSource(tenantId);
				schema = resolveDatabasePerTenantSchema(tenantId, tenantDs);
			} else {
				createdSchema = ensureSchemaExists(schema);
				// Get the tenant-specific DataSource
				tenantDs = registry.getDataSource(tenantId);
			}

			log.info("Starting schema migration for tenant '{}' (schema: '{}')", tenantId, schema);

			// Run Flyway
			FluentConfiguration flywayConfiguration = Flyway.configure()
					.dataSource(tenantDs)
					.locations(migrationLocations)
					.baselineOnMigrate(baselineOnMigrate)
					.baselineVersion("0");
			if (!databasePerTenant) {
				flywayConfiguration.schemas(schema);
			}
			if (!placeholders.isEmpty()) {
				flywayConfiguration.placeholders(placeholders);
			}
			Flyway flyway = flywayConfiguration.load();

			int migrations = flyway.migrate().migrationsExecuted;
			log.info("Tenant '{}' migration complete — {} scripts applied", tenantId, migrations);

			// Publish event
			publishEvent(tenantId, schema, migrations);
			recordSuccess(tenantId);

		} catch (Exception e) {
			recordFailure(tenantId, e);
			cleanupFailedMigration(tenantId, schema, createdSchema, e);
			throw new TenantMigrationException(tenantId, schema, e);
		}
	}

	/**
	 * Migrates all tenants reported by the configured
	 * {@code setTenantIdProvider(...)} tenant id provider.
	 *
	 * <p>This deliberately no longer iterates the lazy pool registry
	 * ({@code registry.activeTenantIds()}), which is empty at startup and made a startup
	 * migration a silent no-op. Configure a provider (auto-configuration wires the tenant
	 * repository) or use {@link #migrateAll(Collection)} with an explicit list.
	 */
	public void migrateAll() {
		if (tenantIdProvider == null) {
			log.warn("migrateAll() called but no tenant id provider is configured — no tenants migrated. "
					+ "Configure one with setTenantIdProvider(...) (auto-configuration wires the tenant "
					+ "repository) or call migrateAll(Collection<String>) with an explicit list.");
			return;
		}
		Collection<String> tenantIds = tenantIdProvider.get();
		migrateAll(tenantIds != null ? tenantIds : List.of());
	}

	/**
	 * Migrates the explicit list of tenants. Use at startup (or from an admin job) to bring
	 * known tenants up to the latest schema version.
	 *
	 * @param tenantIds the tenant ids to migrate; must not be null (null entries are skipped)
	 */
	public void migrateAll(Collection<String> tenantIds) {
		Objects.requireNonNull(tenantIds, "tenantIds must not be null");
		log.info("Running schema migrations for {} tenants", tenantIds.size());
		for (String tenantId : tenantIds) {
			if (tenantId != null) {
				migrate(tenantId);
			}
		}
	}

	/**
	 * Drops the schema for the given tenant and evicts its cached pool. Intended for cleanup
	 * when a provisioning run created a tenant row and schema but then failed before the tenant
	 * became usable. Idempotent ({@code DROP SCHEMA IF EXISTS}) for {@code SCHEMA_PER_TENANT}.
	 *
	 * <p>Under {@code DATABASE_PER_TENANT} the framework only evicts the tenant's cached
	 * DataSource and logs a warning: the tenant's database belongs to the application, and
	 * dropping through the platform/bootstrap connection would target a different database.
	 * Dropping that database is the application's responsibility.
	 *
	 * @param tenantId the tenant whose schema should be removed; must not be null
	 * @throws TenantMigrationException if the drop fails
	 */
	public void dropSchema(String tenantId) {
		Objects.requireNonNull(tenantId, "tenantId must not be null");

		if (strategy == TenantSchemaStrategy.DATABASE_PER_TENANT) {
			evictPoolQuietly(tenantId, "while dropping schema");
			log.warn("Strategy is DATABASE_PER_TENANT — evicted the tenant DataSource for '{}' but "
					+ "executed no DDL: tenant databases are provisioned and dropped by the application",
					tenantId);
			return;
		}

		if (strategy == TenantSchemaStrategy.SHARED) {
			// No per-tenant schema exists, so there is nothing to drop: running DROP SCHEMA here
			// would be a no-op that still reads as "the tenant's data was erased". Evicting the
			// pool is all this initializer can honestly do; erasing shared rows is the
			// application's (see canDropSchema()).
			evictPoolQuietly(tenantId, "while dropping schema");
			log.warn("Strategy is SHARED — evicted the cached DataSource for '{}' but executed no "
					+ "DDL: tenants share one schema, so their rows must be erased by a purger",
					tenantId);
			return;
		}

		String schema = schemaNameResolver.resolveSchema(tenantId);
		log.info("Dropping schema '{}' for tenant '{}'", schema, tenantId);

		evictPoolQuietly(tenantId, "while dropping schema");

		Optional<String> dropSql = dropSchemaSql(schema);
		if (dropSql.isEmpty()) {
			return;
		}
		try {
			executeDropSql(dropSql.get());
			log.info("Dropped schema '{}' for tenant '{}'", schema, tenantId);
		} catch (Exception e) {
			throw new TenantMigrationException(tenantId, schema, e);
		}
	}

	// -------------------------------------------------------------------------
	// Helpers
	// -------------------------------------------------------------------------

	/**
	 * Creates the given schema if it doesn't already exist, using the platform/bootstrap
	 * connection ({@code registry.getDataSource(null)} — plain, no schema-switch SQL). Only
	 * reached for {@link TenantSchemaStrategy#SCHEMA_PER_TENANT}: with one database per tenant
	 * the platform connection belongs to a different database than the tenant's.
	 *
	 * <p>No-op when {@link #autoCreateSchema} is {@code false}, when {@link #dialect} is
	 * unset, or when the configured dialect has no create-schema DDL equivalent (see
	 * {@link DatabaseDialect#buildCreateSchemaSql(String)}, e.g. Oracle).
	 *
	 * @return {@code true} if this call created the schema (it did not exist beforehand)
	 */
	private boolean ensureSchemaExists(String schema) throws SQLException {
		if (!autoCreateSchema || dialect == null) {
			return false;
		}
		Optional<String> createSchemaSql = dialect.buildCreateSchemaSql(schema);
		if (createSchemaSql.isEmpty()) {
			return false;
		}

		DataSource bootstrapDs = registry.getDataSource(null);
		try (Connection connection = bootstrapDs.getConnection()) {
			boolean existedBefore = schemaExists(connection, schema);
			try (Statement statement = connection.createStatement()) {
				statement.execute(createSchemaSql.get());
			}
			if (!existedBefore) {
				log.debug("Created schema '{}' (dialect: {})", schema, dialect);
				return true;
			}
			log.debug("Ensured schema '{}' exists (dialect: {})", schema, dialect);
			return false;
		}
	}

	/**
	 * Returns the schema migrations should target for a {@code DATABASE_PER_TENANT} tenant: the
	 * tenant DataSource's own default schema. The tenant database is already the isolation
	 * boundary and the application's provider selected it; {@link SchemaNameResolver} names
	 * schemas inside a shared database and is not used to pick a schema here. Falls back to the
	 * resolved name only as a non-null label when the driver cannot report its default schema —
	 * Flyway still uses the connection's own default schema either way.
	 */
	private String resolveDatabasePerTenantSchema(String tenantId, DataSource tenantDs) {
		try (Connection connection = tenantDs.getConnection()) {
			String defaultSchema = connection.getSchema();
			if (defaultSchema != null && !defaultSchema.isBlank()) {
				return defaultSchema;
			}
		} catch (SQLException e) {
			log.debug("Could not determine the default schema of the database for tenant '{}' — "
					+ "Flyway will use the connection's default schema", tenantId, e);
		}
		return schemaNameResolver.resolveSchema(tenantId);
	}

	private void recordSuccess(String tenantId) {
		status.updateAndGet(current -> current.withSuccess(tenantId, Instant.now()));
	}

	private void recordFailure(String tenantId, Exception failure) {
		status.updateAndGet(current -> current.withFailure(tenantId, describe(failure), Instant.now()));
	}

	private void recordSkippedShared() {
		status.updateAndGet(TenantMigrationStatus::withSkippedShared);
	}

	/**
	 * A failure description short enough for a health endpoint, keeping the exception type so the
	 * cause is still recognisable when the message alone is not.
	 */
	private static String describe(Exception failure) {
		String message = failure.getMessage();
		String text = failure.getClass().getSimpleName() + (message == null ? "" : ": " + message);
		return text.length() <= 500 ? text : text.substring(0, 500) + "…";
	}

	private void evictPoolQuietly(String tenantId, String context) {
		try {
			registry.evict(tenantId);
		} catch (Exception e) {
			log.error("Failed to evict pool for tenant '{}' {}", tenantId, context, e);
		}
	}

	private void cleanupFailedMigration(String tenantId, String schema, boolean createdSchema, Exception failure) {
		try {
			registry.evict(tenantId);
		} catch (Exception evictEx) {
			log.error("Failed to evict tenant pool for '{}' after migration failure", tenantId, evictEx);
			failure.addSuppressed(evictEx);
		}
		if (createdSchema) {
			Optional<String> dropSql = dropSchemaSql(schema);
			if (dropSql.isPresent()) {
				try {
					executeDropSql(dropSql.get());
					log.warn("Dropped schema '{}' for tenant '{}' after failed migration", schema, tenantId);
				} catch (Exception dropEx) {
					log.error("Failed to drop schema '{}' for tenant '{}' after failed migration",
							schema, tenantId, dropEx);
					failure.addSuppressed(dropEx);
				}
			}
		}
	}

	private Optional<String> dropSchemaSql(String schema) {
		if (dialect == null) {
			log.warn("Cannot drop schema '{}' — no DatabaseDialect configured", schema);
			return Optional.empty();
		}
		Optional<String> dropSql = dialect.buildDropSchemaSql(schema);
		if (dropSql.isEmpty()) {
			log.warn("Dialect {} has no drop-schema SQL — schema '{}' was left in place", dialect, schema);
		}
		return dropSql;
	}

	private void executeDropSql(String dropSql) throws SQLException {
		DataSource bootstrapDs = registry.getDataSource(null);
		try (Connection connection = bootstrapDs.getConnection();
				Statement statement = connection.createStatement()) {
			statement.execute(dropSql);
		}
	}

	private static boolean schemaExists(Connection connection, String schema) throws SQLException {
		try (ResultSet rs = connection.getMetaData().getSchemas()) {
			while (rs.next()) {
				String name = rs.getString("TABLE_SCHEM");
				if (name != null && name.equalsIgnoreCase(schema)) {
					return true;
				}
			}
		}
		return false;
	}

	private void publishEvent(String tenantId, String schema, int migrationsApplied) {
		if (eventPublisher != null) {
			try {
				eventPublisher.publishEvent(
						new TenantMigrationCompletedEvent(this, tenantId, schema, migrationsApplied));
			} catch (Exception e) {
				log.debug("Failed to publish TenantMigrationCompletedEvent", e);
			}
		}
	}
}
