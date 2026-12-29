package com.holonplatform.multitenant.data.migration;

import java.util.Arrays;
import java.util.Objects;
import java.util.function.Supplier;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.flywaydb.core.api.output.MigrateResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;

import com.holonplatform.multitenant.TenantContext;

/**
 * Applies the framework's own <em>platform-schema</em> migrations - the tables the framework
 * addresses in platform scope, which no tenant schema can hold: the cluster-wide job lock and the
 * record of when each scheduled job last ran.
 *
 * <h2>Why the framework does this itself</h2>
 * <p>Until this existed, every application had to write the DDL for those tables by hand, and a
 * framework upgrade that changed one of them became a per-application migration project. The
 * scripts now ship on {@code classpath:db/platform-migration} and are applied here at startup.
 *
 * <h2>Why the history table is its own</h2>
 * <p>The platform migrations keep their own Flyway history table, so their versions can never
 * collide with the tenant-schema history ({@code V1__}, {@code V1.1__} ...) or with an
 * application's own numbering - including in a shared-schema deployment, where the tenant scripts
 * and the platform scripts run against the same database. An application must therefore
 * <em>not</em> add {@code classpath:db/platform-migration} to its own Flyway locations.
 *
 * <h2>Baseline</h2>
 * <p>{@code baselineOnMigrate} is on and the baseline version is {@code 0}, so an application that
 * already has a populated platform schema (created before this existed) is baselined and still gets
 * every framework script applied on top. The scripts are idempotent, so re-applying them over an
 * existing schema is safe.
 *
 * <h2>Which connection</h2>
 * <p>The migration runs inside {@link TenantContext#callInPlatformScope}, so the tenant-aware
 * DataSource routes it to the platform pool even when a tenant happens to be bound to the thread.
 */
public class PlatformSchemaInitializer implements InitializingBean {

	/** The Flyway history table the platform migrations keep. */
	public static final String DEFAULT_HISTORY_TABLE = "tenant_platform_schema_history";

	/** The classpath location the framework's platform migrations ship on. */
	public static final String DEFAULT_LOCATION = "classpath:db/platform-migration";

	/**
	 * The classpath location of the operator tables (audit, billing, quota) in the platform
	 * schema. Added to the platform locations only when
	 * {@code holon.tenant.data.operator-tables-in-platform} is true.
	 */
	public static final String OPERATOR_TABLES_LOCATION = "classpath:db/platform-operator-migration";

	private static final Logger log = LoggerFactory.getLogger(PlatformSchemaInitializer.class);

	/**
	 * Where the platform connection comes from. Resolved on every {@link #migrate()} call rather
	 * than once at construction: an initializer that is switched off must not open the platform
	 * pool as a side effect of being created.
	 */
	private final Supplier<DataSource> dataSourceSupplier;

	private String[] migrationLocations = { DEFAULT_LOCATION };

	private String historyTable = DEFAULT_HISTORY_TABLE;

	private boolean baselineOnMigrate = true;

	private String baselineVersion = "0";

	private boolean enabled = true;

	/**
	 * Schema the migrations target; {@code null} (the default) uses the connection's own schema.
	 * See {@link #setSchema(String)}.
	 */
	private String schema;

	/**
	 * Creates a new initializer over a fixed platform DataSource.
	 *
	 * @param dataSource the platform DataSource; must not be null
	 */
	public PlatformSchemaInitializer(DataSource dataSource) {
		Objects.requireNonNull(dataSource, "dataSource must not be null");
		this.dataSourceSupplier = () -> dataSource;
	}

	/**
	 * Creates a new initializer that asks for the platform DataSource when it actually migrates.
	 *
	 * <p>This is what the auto-configuration uses: the platform pool is opened by
	 * {@code TenantDataSourceRegistry.getDataSource(null)}, and an application that switched the
	 * migration off (or that has nothing to migrate) must not pay for that pool just because the
	 * bean exists.
	 *
	 * @param dataSourceSupplier supplies the platform DataSource; must not be null, and must not
	 *        return {@code null}
	 */
	public PlatformSchemaInitializer(Supplier<DataSource> dataSourceSupplier) {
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

	/**
	 * Names the schema the platform migrations target. {@code null} (the default) uses whatever
	 * schema the connection points at.
	 *
	 * <p>Set it together with {@code holon.tenant.data.platform-schema}: it makes the history table
	 * and every script land in the platform schema explicitly, instead of relying on the
	 * connection's current schema — which is what makes the run correct on a connection that is
	 * switched by init SQL.
	 *
	 * @param schema the platform schema name, or {@code null} for the connection's schema
	 */
	public void setSchema(String schema) {
		this.schema = schema;
	}

	/** Turns the platform migration off. Default: {@code true}. */
	public void setEnabled(boolean enabled) {
		this.enabled = enabled;
	}

	@Override
	public void afterPropertiesSet() {
		migrate();
	}

	/**
	 * Applies the platform migrations.
	 *
	 * @return how many migrations were applied; {@code 0} when nothing was due or the initializer is
	 *         disabled
	 */
	public int migrate() {
		if (!enabled) {
			log.info("Platform schema migration is disabled: the framework's platform tables are not created");
			return 0;
		}
		MigrateResult result = TenantContext.callInPlatformScope(() -> {
			DataSource dataSource = dataSourceSupplier.get();
			if (dataSource == null) {
				throw new IllegalStateException("The platform DataSource supplier returned null, so the "
						+ "framework's platform-schema migrations cannot be applied. A TenantDataSourceProvider "
						+ "must answer getDataSource(null) with the platform/bootstrap connection.");
			}
			FluentConfiguration configuration = Flyway.configure()
					.dataSource(dataSource)
					.locations(migrationLocations)
					.table(historyTable)
					.baselineOnMigrate(baselineOnMigrate)
					.baselineVersion(baselineVersion);
			if (schema != null) {
				configuration.schemas(schema);
			}
			return configuration.load().migrate();
		});
		log.info("Platform schema: applied {} migration(s) from {} (history table '{}')",
				Integer.valueOf(result.migrationsExecuted), Arrays.toString(migrationLocations), historyTable);
		return result.migrationsExecuted;
	}
}
