package com.holonplatform.multitenant.data.migration;

import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.Supplier;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;

import com.holonplatform.multitenant.TenantContext;

/**
 * Applies the framework's <em>tenant-schema</em> migrations to the one shared schema, for
 * deployments that run under
 * {@link com.holonplatform.multitenant.data.TenantSchemaStrategy#SHARED}.
 *
 * <h2>Why this exists</h2>
 * <p>Under {@code SHARED} every tenant's rows live in the platform schema, so the framework's
 * tenant tables have to exist <em>there</em>: {@code audit_entries}, {@code tenant_billing_invoice},
 * {@code tenant_quota_usage}, {@code tenant_users} and the rest are read and written through the
 * platform connection, and the operator console reads them in platform scope. Until this existed an
 * application had to point its own Flyway at {@code classpath:db/tenant-migration} and remember why;
 * a console that was dropped into a shared-schema deployment failed at the first audit or invoice
 * read with "table not found".
 *
 * <p>This is deliberately <strong>not</strong> the per-tenant provisioning
 * {@link TenantSchemaInitializer} does: that one creates a schema per tenant, which under
 * {@code SHARED} would build tables no query ever reads and nothing drops at offboarding. Here there
 * is exactly one schema, and it is migrated once, at startup.
 *
 * <h2>What this does not do</h2>
 * <p>Creating the tables adds no isolation. Under {@code SHARED} the framework still injects no
 * {@code tenant_id} predicate, filter or interceptor: every query an application writes must scope
 * itself to the current tenant, exactly as before.
 *
 * <h2>Why the history table is its own</h2>
 * <p>The same reason as {@link PlatformSchemaInitializer}: the versions of the shipped scripts
 * ({@code V1__}, {@code V1.1__} ...) must not land in an application's own Flyway history, where
 * they would collide with its own numbering. An application must therefore <em>not</em> add
 * {@code classpath:db/tenant-migration} to its own Flyway locations; if it already does, the scripts
 * are applied twice — into two histories, harmlessly, because they are idempotent — and the
 * auto-configuration says so in a warning.
 *
 * <h2>Baseline</h2>
 * <p>{@code baselineOnMigrate} is on and the baseline version is {@code 0}, so a shared schema that
 * already holds the framework's tables (created by an application that ran the scripts itself
 * before this existed) is baselined and still receives every script on top.
 *
 * <h2>Which connection</h2>
 * <p>The migration runs inside {@link TenantContext#callInPlatformScope}, so the tenant-aware
 * DataSource routes it to the platform/shared connection even when a tenant happens to be bound to
 * the thread.
 */
public class SharedSchemaInitializer implements InitializingBean {

	/** The Flyway history table the shared-schema run keeps. */
	public static final String DEFAULT_HISTORY_TABLE = "tenant_shared_schema_history";

	/** The classpath location the framework's tenant migrations ship on. */
	public static final String DEFAULT_LOCATION = "classpath:db/tenant-migration";

	private static final Logger log = LoggerFactory.getLogger(SharedSchemaInitializer.class);

	/**
	 * Where the shared connection comes from. Resolved on every {@link #migrate()} call rather than
	 * once at construction: an initializer that is switched off must not open the platform pool as a
	 * side effect of being created.
	 */
	private final Supplier<DataSource> dataSourceSupplier;

	private String[] migrationLocations = { DEFAULT_LOCATION };

	private String historyTable = DEFAULT_HISTORY_TABLE;

	private boolean baselineOnMigrate = true;

	private String baselineVersion = "0";

	private boolean enabled = true;

	/**
	 * Creates a new initializer over a fixed DataSource.
	 *
	 * @param dataSource the shared/platform DataSource; must not be null
	 */
	public SharedSchemaInitializer(DataSource dataSource) {
		Objects.requireNonNull(dataSource, "dataSource must not be null");
		this.dataSourceSupplier = () -> dataSource;
	}

	/**
	 * Creates a new initializer that asks for the shared DataSource when it actually migrates.
	 *
	 * @param dataSourceSupplier supplies the shared/platform DataSource; must not be null, and must
	 *        not return {@code null}
	 */
	public SharedSchemaInitializer(Supplier<DataSource> dataSourceSupplier) {
		this.dataSourceSupplier = Objects.requireNonNull(dataSourceSupplier, "dataSourceSupplier must not be null");
	}

	/** Sets the migration locations. Default: {@value #DEFAULT_LOCATION}. */
	public void setMigrationLocations(String... locations) {
		Objects.requireNonNull(locations, "locations must not be null");
		if (locations.length == 0) {
			throw new IllegalArgumentException("At least one migration location is required");
		}
		this.migrationLocations = locations;
	}

	/** Sets the Flyway history table. Default: {@value #DEFAULT_HISTORY_TABLE}. */
	public void setHistoryTable(String historyTable) {
		this.historyTable = Objects.requireNonNull(historyTable, "historyTable must not be null");
	}

	/** Controls {@code baselineOnMigrate}. Default: {@code true}. */
	public void setBaselineOnMigrate(boolean baselineOnMigrate) {
		this.baselineOnMigrate = baselineOnMigrate;
	}

	/** Sets the baseline version used when an existing schema is baselined. Default: {@code "0"}. */
	public void setBaselineVersion(String baselineVersion) {
		this.baselineVersion = Objects.requireNonNull(baselineVersion, "baselineVersion must not be null");
	}

	/** Turns the shared-schema migration off. Default: {@code true}. */
	public void setEnabled(boolean enabled) {
		this.enabled = enabled;
	}

	@Override
	public void afterPropertiesSet() {
		migrate();
	}

	/**
	 * Whether at least one configured location actually exists, so a deployment that does not have the
	 * framework's tenant scripts on its classpath is skipped with a warning instead of failing.
	 *
	 * <p>Only {@code classpath:} locations are probed; anything else (a filesystem or URL location) is
	 * left to Flyway, which reports a real problem with it.
	 */
	private boolean anyLocationIsOnTheClasspath() {
		ResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
		for (String location : migrationLocations) {
			if (location == null || !location.startsWith("classpath:")) {
				return true;
			}
			String path = location.substring("classpath:".length());
			try {
				if (resolver.getResources("classpath*:" + path + "/**").length > 0) {
					return true;
				}
			} catch (IOException e) {
				// An unreadable location is a real problem: let Flyway report it rather than skipping.
				log.debug("Could not probe the shared-schema migration location '{}'", location, e);
				return true;
			}
		}
		return false;
	}

	/**
	 * Applies the tenant-schema migrations to the shared schema.
	 *
	 * @return how many migrations were applied; {@code 0} when nothing was due or the initializer is
	 *         disabled
	 */
	public int migrate() {
		if (!enabled) {
			log.info("Shared-schema migration is disabled: the framework's tenant tables are not created "
					+ "in the shared schema");
			return 0;
		}
		if (!anyLocationIsOnTheClasspath()) {
			// Not an error: the framework's tenant scripts ship in tenant-onboarding, and a shared-schema
			// deployment that uses neither provisioning nor the modules backed by those tables does not
			// have to depend on it. Failing here would break such a deployment on upgrade. What must not
			// happen is a silent skip, so the warning says what is missing and what to do about it.
			log.warn("None of the shared-schema migration locations {} exists on the classpath, so the "
					+ "framework's tenant tables (audit_entries, tenant_billing_invoice, tenant_quota_usage, "
					+ "tenant_users, ...) were NOT created in the shared schema. An application that uses the "
					+ "audit, billing, quotas, identity or invitations modules under SHARED must put "
					+ "holon-multi-tenant-onboarding on the classpath, or point "
					+ "holon.tenant.data.shared-migration.locations at its own copy of the scripts.",
					Arrays.toString(migrationLocations));
			return 0;
		}
		MigrateResult result = TenantContext.callInPlatformScope(() -> {
			DataSource dataSource = dataSourceSupplier.get();
			if (dataSource == null) {
				throw new IllegalStateException("The shared DataSource supplier returned null, so the "
						+ "framework's tenant-schema migrations cannot be applied to the shared schema. A "
						+ "TenantDataSourceProvider must answer getDataSource(null) with the platform/shared "
						+ "connection.");
			}
			return Flyway.configure()
					.dataSource(dataSource)
					.locations(migrationLocations)
					.table(historyTable)
					.baselineOnMigrate(baselineOnMigrate)
					.baselineVersion(baselineVersion)
					.load()
					.migrate();
		});
		log.info("Shared schema: applied {} migration(s) from {} (history table '{}')",
				Integer.valueOf(result.migrationsExecuted), Arrays.toString(migrationLocations), historyTable);
		return result.migrationsExecuted;
	}
}